"""Desktop CPU retrieval check with an existing annotated illustration corpus."""
import argparse
import io
import json
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort
import psutil
from PIL import Image, ImageDraw, ImageEnhance, ImageOps

EDGE = 224
MEAN = np.array([.485, .456, .406], dtype=np.float32)
STD = np.array([.229, .224, .225], dtype=np.float32)
QUADRANTS = ((0, 0, 2/3, 2/3), (1/3, 0, 1, 2/3), (0, 1/3, 2/3, 1), (1/3, 1/3, 1, 1))


def json_file(path):
    return json.loads(Path(path).read_text(encoding="utf-8-sig"))


def open_image(path):
    with Image.open(path) as original:
        image = ImageOps.exif_transpose(original).convert("RGBA")
    background = Image.new("RGBA", image.size, "white")
    return Image.alpha_composite(background, image).convert("RGB")


def unit(values):
    norm = np.linalg.norm(values, axis=-1, keepdims=True)
    return values / np.maximum(norm, 1e-9)


class Encoder:
    def __init__(self, path, patch, registers=0):
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        options.add_session_config_entry("session.intra_op.allow_spinning", "0")
        started = time.perf_counter()
        self.session = ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])
        self.load_ms = (time.perf_counter()-started)*1000
        self.patch = patch
        self.registers = registers
        self.elapsed = []

    def encode(self, image):
        started = time.perf_counter()
        w, h = image.size
        w, h = round(w*EDGE/max(w,h)), round(h*EDGE/max(w,h))
        if self.patch:
            canvas = Image.new("RGB", (EDGE,EDGE), "white")
            left, top = (EDGE-w)//2, (EDGE-h)//2
            canvas.paste(image.resize((max(1,w),max(1,h)), Image.Resampling.BILINEAR), (left,top))
        else:
            canvas = image.resize((EDGE,EDGE), Image.Resampling.BILINEAR)
        data = ((np.asarray(canvas,dtype=np.float32)/255 - MEAN)/STD).transpose(2,0,1)[None]
        tokens = self.session.run(None,{"pixel_values":np.ascontiguousarray(data)})[0][0]
        result = tokens
        if self.patch:
            patches = EDGE//self.patch
            yy, xx = np.mgrid[:patches,:patches].reshape(2,-1)
            x = ((xx+.5)*self.patch-left)/max(1,w)
            y = ((yy+.5)*self.patch-top)/max(1,h)
            spatial = tokens[1+self.registers:]
            blocks = [tokens[0]]
            for x0,y0,x1,y1 in ((0,0,1,1), *QUADRANTS):
                mask = (x>=x0)&(x<x1)&(y>=y0)&(y<y1)
                blocks.append(spatial[mask].mean(axis=0) if mask.any() else np.zeros(tokens.shape[1]))
            result = np.asarray(blocks)
        self.elapsed.append((time.perf_counter()-started)*1000)
        return unit(result).astype(np.float32)

    def perf(self):
        warm = self.elapsed[1:] or self.elapsed
        return {"cold_session_ms":round(self.load_ms,1), "first_encode_ms":round(self.elapsed[0],1),
                "median_ms":round(float(np.median(warm)),1), "p95_ms":round(float(np.percentile(warm,95)),1)}


def variants(image):
    w,h = image.size
    small = ImageOps.contain(image,(244,244))
    buffer = io.BytesIO()
    small.save(buffer,"JPEG",quality=22)
    yield "resize_jpeg", Image.open(buffer).convert("RGB")
    border = ImageOps.expand(ImageEnhance.Color(image).enhance(.38), max(4,min(w,h)//18), "black")
    ImageDraw.Draw(border).rectangle((0,border.height*0.89,border.width*.55,border.height*.94), fill="#8ea7ac")
    yield "tone_border_watermark", border
    crop = image.crop((int(.17*w),int(.12*h),int(.86*w),int(.84*h)))
    cw,ch = crop.size
    patch_box = (int(.3*cw),int(.23*ch),int(.72*cw),int(.64*ch))
    mosaic = crop.crop(patch_box).resize((7,7)).resize((patch_box[2]-patch_box[0],patch_box[3]-patch_box[1]),Image.Resampling.NEAREST)
    crop.paste(mosaic, patch_box[:2])
    yield "crop_mosaic", crop
    scaled = ImageOps.contain(image,(280,260))
    screen = Image.new("RGB",(480,580),"#282d39")
    screen.paste(scaled,(41,147))
    draw = ImageDraw.Draw(screen)
    draw.rectangle((40,48,348,83),fill="#7893aa")
    draw.ellipse((181,182,248,244),fill="#f56749")
    yield "screenshot_sticker", screen
    yield "small_crop", image.crop((int(.28*w),int(.25*h),int(.55*w),int(.55*h)))


def ordinal(scores, position):
    return int(1+np.count_nonzero(scores>scores[position]))


def tags(row):
    weighted = {tag: .4 for tag in row["general_pred"]}
    for group in ("role_top3","artist_top3"):
        for tag,score in row[group]:
            weighted[tag] = float(score)
    return weighted


def tag_vector(rows):
    weighted = [tags(row) for row in rows]
    vocabulary = {tag:i for i,tag in enumerate(sorted(set().union(*weighted)))}
    matrix = np.zeros((len(rows),len(vocabulary)),dtype=np.float32)
    for i,row in enumerate(weighted):
        for tag,score in row.items():
            matrix[i,vocabulary[tag]]=score
    return unit(matrix)


def ranking_summary(values):
    return {kind:{"queries":len(ranks),"top1":sum(r<=1 for r in ranks),
                  "top10":sum(r<=10 for r in ranks),"top20":sum(r<=20 for r in ranks),
                  "worst_rank":max(ranks)} for kind,ranks in values.items()}


def role_precision(matrix, eligible, roles):
    fractions = []
    for i in eligible:
        top = [j for j in np.argsort(-matrix[i]) if j != i][:10]
        fractions.append(sum(bool(roles[i] & roles[j]) for j in top) / len(top))
    return round(float(np.mean(fractions)),4) if eligible else None


def frame(image, directory, index):
    path = directory / f"{index}.png"
    ImageOps.contain(image, (448,448), Image.Resampling.BILINEAR).save(path)
    return path.name


def hard_negatives(image, other):
    w,h = image.size
    for edge in (.36,.54):
        width,height=int(w*edge),int(h*edge)
        result=image.copy()
        result.paste(ImageOps.fit(other,(width,height)),((w-width)//2,(h-height)//2))
        yield "shared_background",result


def run(args):
    root = Path(args.images)
    haruka,pixai = [json_file(path)["rows"] for path in (args.haruka,args.pixai)]
    assert [r["id"] for r in haruka]==[r["id"] for r in pixai]
    annotated = [root/r["folder"]/r["path"] for r in haruka]
    assert all(p.is_file() for p in annotated)
    extra = [p for p in sorted(root.glob("sample*/*")) if p.suffix.lower() in {".jpeg",".jpg",".png",".webp"}
             and p not in set(annotated)]
    gallery = annotated+extra[:args.gallery-len(annotated)]
    metadata = json_file(args.metadata)
    categories = {tag:metadata["tag_to_category"][tag] for tag in metadata["tag_to_category"]}
    roles = [{tag for tag in r["ref_tags"] if categories.get(tag)=="character"} for r in haruka]
    eligible = [i for i in range(len(roles)) if any(i!=j and roles[i]&roles[j] for j in range(len(roles)))]
    query_ids=list(range(args.start,args.start+12))
    report = {"gallery":len(gallery),"annotated_comparison_gallery":len(annotated),"annotated_role_queries":len(eligible),
              "query_original_indices":query_ids,"process_rss_before_mb":round(psutil.Process().memory_info().rss/1e6,1)}
    for name,matrix in (("haruka",tag_vector(haruka)),("pixai",tag_vector(pixai))):
        report[name]={"role_precision_at_10":role_precision(matrix @ matrix.T, eligible, roles)}
    frames=Path(args.fixtures) if args.fixtures else None
    if frames:
        frames.mkdir(parents=True,exist_ok=True)
    dino_queries={}
    fusion={}
    for name,path,patch,registers in (("dinov2",args.dinov2,14,0),("dinov3",args.dinov3,16,4),("sscd",args.sscd,0,0)):
        encoder=Encoder(path,patch,registers)
        descriptors=np.asarray([encoder.encode(open_image(p)) for p in gallery])
        trial={kind:[] for kind,_ in variants(open_image(gallery[query_ids[0]]))}
        pairs=[]
        for i in query_ids:
            original=open_image(gallery[i])
            query_images=list(variants(original))
            if frames and name=="sscd":
                query_images.extend(hard_negatives(original,open_image(gallery[(i+12)%len(annotated)])))
                truth=frame(original,frames,"target-"+str(i))
            for kind,image in query_images:
                query=encoder.encode(image)
                if patch:
                    scores=descriptors[:,0]@query[0]
                    if kind=="small_crop":
                        scores=np.maximum(scores*.92,np.max(descriptors[:,1:]@query[1],axis=1))
                else:
                    scores=descriptors@query
                if kind in trial:
                    trial[kind].append(ordinal(scores,i))
                    if name=="dinov2":
                        dino_queries[(i,kind)]=scores
                    elif name=="sscd":
                        dino_weight,copy_weight=(.45,.60) if kind=="small_crop" else (.65,.32)
                        combined=dino_weight*dino_queries[(i,kind)]+copy_weight*scores
                        fusion.setdefault(kind,[]).append(ordinal(combined,i))
                if frames and name=="sscd":
                    query_file=frame(image,frames,"query-"+str(len(pairs)))
                    pairs.append(f"{kind}\t{query_file}\t{truth}\t{float(scores[i]):.6f}")
        whole=descriptors[:len(annotated),0] if patch else descriptors[:len(annotated)]
        report[name]={"variants":ranking_summary(trial),"performance":encoder.perf(),
                      "role_precision_at_10":role_precision(whole@whole.T, eligible, roles),
                      "process_rss_mb":round(psutil.Process().memory_info().rss/1e6,1)}
        if pairs:
            (frames/"pairs.tsv").write_text("\n".join(pairs),encoding="utf-8")
        print(name,report[name],flush=True)
        del encoder
    report["model_fusion"]={"variants":ranking_summary(fusion)}
    print("model_fusion",report["model_fusion"],flush=True)
    Path(args.output).write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    for option in ("images","haruka","pixai","metadata","dinov2","dinov3","sscd","output"):
        parser.add_argument("--"+option,required=True)
    parser.add_argument("--gallery",type=int,default=300)
    parser.add_argument("--start",type=int,default=40,help="First of 12 distinct annotated images for the query set")
    parser.add_argument("--fixtures",help="Optional query/target frames and SSCD scores for the JVM alignment probe")
    run(parser.parse_args())
