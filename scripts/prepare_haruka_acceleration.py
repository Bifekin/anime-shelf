"""Freeze/fold Haruka for QNN. Reference original verified ONNX weight byte ranges.

Run with the original haruka.onnx and an output folder. No weight quantization.
The resulting tiny graph and manifest can be bundled; original weights stay downloaded.
"""
import argparse, hashlib, json, mmap, pathlib, collections, shutil
import numpy as np
import onnx
import onnxruntime as ort
from onnx import helper, numpy_helper

SHA = 'b28b2297e3b17609ee4f1bb211f4f84906cfa9b35fad7f51a99bd492c774d2f5'
WEIGHTS = 'haruka-base-b28b2297-rgb448-v1.onnx'

def varint(data, at):
    result=shift=0
    while True:
        value=data[at];at+=1;result|=(value&127)<<shift
        if value<128:return result,at
        shift+=7

def fields(data, start, end):
    while start<end:
        tag,start=varint(data,start);kind=tag&7;number=tag>>3
        if kind==2:
            length,start=varint(data,start);yield number,start,start+length;start+=length
        elif kind==0: _,start=varint(data,start)
        elif kind==1:start+=8
        elif kind==5:start+=4
        else:raise ValueError(kind)

def main(args):
    source_sha = 'e97dc5be1d3fa8a38b4bd4dffe8702b2bdc0be5757e4be6531a459b5995a8fa2' if args.large else SHA
    weights = 'haruka-large-e97dc5be-rgb448-v1.onnx' if args.large else WEIGHTS
    graph_name = 'haruka-large-qnn' if args.large else 'haruka-qnn'
    original=pathlib.Path(args.model).resolve();out=pathlib.Path(args.output);out.mkdir(parents=True,exist_ok=True)
    assert hashlib.file_digest(original.open('rb'),'sha256').hexdigest()==source_sha
    offsets={}
    with original.open('rb') as file, mmap.mmap(file.fileno(),0,access=mmap.ACCESS_READ) as data:
        for number,start,end in fields(data,0,len(data)):
            if number!=7:continue
            for number,start,end in fields(data,start,end):
                if number!=5:continue
                name=raw=None
                for number,start,end in fields(data,start,end):
                    if number==8:name=data[start:end].decode()
                    if number==9:raw=(start,end-start)
                if name and raw:offsets[name]=raw
    m=onnx.load(original)
    m.graph.input[0].type.tensor_type.shape.dim[0].dim_value=1
    m.graph.output[0].type.tensor_type.shape.dim[0].dim_value=1
    nodes=[]
    for node in m.graph.node:
        if node.op_type!='Einsum':nodes.append(node);continue
        assert helper.get_attribute_value(node.attribute[0])==b'bqd,qdf->bqf'
        axes='accel_axes';m.graph.initializer.append(numpy_helper.from_array(np.array([2],np.int64),axes))
        nodes += [helper.make_node('Unsqueeze',[node.input[0],axes],['accel_u']),
                  helper.make_node('MatMul',['accel_u',node.input[1]],['accel_m']),
                  helper.make_node('Squeeze',['accel_m',axes],list(node.output))]
    del m.graph.node[:];m.graph.node.extend(nodes)
    fixed=out/'haruka-fixed.onnx';onnx.save(m,fixed);del m
    optimized=out/'haruka-folded.onnx'
    options=ort.SessionOptions();options.intra_op_num_threads=2;options.inter_op_num_threads=1
    options.graph_optimization_level=ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
    options.optimized_model_filepath=str(optimized)
    session=ort.InferenceSession(str(fixed),options,providers=['CPUExecutionProvider']);del session
    m=onnx.load(optimized);reference=onnx.load(original)
    original_hash={name:hashlib.sha256(t.raw_data).hexdigest() for t in reference.graph.initializer if t.raw_data for name in [t.name]}
    del reference
    external=embedded=0
    for t in m.graph.initializer:
        if t.name in offsets and hashlib.sha256(t.raw_data).hexdigest()==original_hash[t.name]:
            offset,length=offsets[t.name]
            t.ClearField('raw_data');t.data_location=onnx.TensorProto.EXTERNAL
            for key,value in [('location',weights),('offset',str(offset)),('length',str(length))]:
                t.external_data.add(key=key,value=value)
            external+=length
        else:embedded+=len(t.raw_data)
    assert external>(1_600_000_000 if args.large else 750_000_000) and embedded<(32_000_000 if args.large else 16_000_000), (external,embedded)
    graph=out/(graph_name+'.onnx');graph.write_bytes(m.SerializeToString())
    info=dict(source_sha256=source_sha,graph_sha256=hashlib.sha256(graph.read_bytes()).hexdigest(),
              graph_bytes=graph.stat().st_size,external_bytes=external,embedded_bytes=embedded,
              inputs=[v.name for v in m.graph.input],outputs=[v.name for v in m.graph.output],
              operators=dict(collections.Counter(n.op_type for n in m.graph.node)))
    (out/(graph_name+'.json')).write_text(json.dumps(info,indent=2),encoding='utf-8');print(info,flush=True)
    # Reopen using the actual external-data layout before shipping the graph.
    linked=out/weights
    if not linked.exists():shutil.copyfile(original,linked)
    check_options=ort.SessionOptions();check_options.intra_op_num_threads=2
    check=ort.InferenceSession(str(graph),check_options,providers=['CPUExecutionProvider'])
    assert check.get_outputs()[0].shape==[1,98782]

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('model');parser.add_argument('output');parser.add_argument('--large',action='store_true');main(parser.parse_args())
