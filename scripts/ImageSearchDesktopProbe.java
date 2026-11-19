package com.animeshelf.app;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import javax.imageio.ImageIO;

/** Run with the two pure-Java descriptors to exercise production alignment and copy thresholds. */
final class ImageSearchDesktopProbe {
    record Sample(VisualFingerprint.Frame frame, VisualFingerprint features) {}

    private static Sample load(Path path) throws Exception {
        BufferedImage bitmap=ImageIO.read(path.toFile());
        int width=bitmap.getWidth(), height=bitmap.getHeight();
        VisualFingerprint.Frame frame=new VisualFingerprint.Frame(width,height,
                bitmap.getRGB(0,0,width,height,null,0,width));
        return new Sample(frame,new VisualFingerprint(frame));
    }

    public static void main(String[] args) throws Exception {
        Path folder=Path.of(args[0]);
        Map<String,Sample> targets=new HashMap<>();
        Map<String,int[]> summary=new TreeMap<>();
        for (String line:Files.readAllLines(folder.resolve("pairs.tsv"))) {
            String[] row=line.split("\t");
            Sample query=load(folder.resolve(row[1]));
            Sample target=targets.get(row[2]);
            if (target==null) {
                target=load(folder.resolve(row[2]));
                targets.put(row[2],target);
            }
            VisualFingerprint.Similarity similarity=query.features.new Lookup().compare(target.features.summary());
            VisualAlignment.Evidence evidence=VisualAlignment.verify(query.frame,query.features.points,target.frame,
                    VisualFingerprint.points(target.features.local()));
            float score=Float.parseFloat(row[3]);
            boolean copy=VisualAlignment.copyEvidence(similarity,evidence,score);
            int[] totals=summary.computeIfAbsent(row[0],key->new int[3]);
            totals[0]++;
            if (evidence!=null) totals[1]++;
            if (copy) totals[2]++;
            System.out.printf(java.util.Locale.ROOT,"%s\t%s\t%d\t%.3f\t%.3f\t%s\t%s%n",row[0],row[2],
                    similarity.wholeDistance(),similarity.corners(),score,
                    evidence==null?"-":String.format(java.util.Locale.ROOT,"%d/%.3f/%s",evidence.inliers(),evidence.agreement(),evidence.reframed()),copy);
        }
        summary.forEach((kind,counts)->System.out.printf("%s total=%d aligned=%d copy=%d%n",kind,counts[0],counts[1],counts[2]));
    }
}
