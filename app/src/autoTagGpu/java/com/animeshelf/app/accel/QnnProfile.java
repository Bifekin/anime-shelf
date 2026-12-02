package com.animeshelf.app.accel;

import android.util.JsonReader;
import java.io.*;

/** Read actual kernel placement. Merely loading the QNN library proves nothing. */
public final class QnnProfile {
    public static boolean used(Reader input)throws IOException{
        try(JsonReader r=new JsonReader(input)){
            r.beginArray();boolean used=false;
            while(r.hasNext()){
                r.beginObject();String cat="",provider="";long duration=0;
                while(r.hasNext())switch(r.nextName()){
                    case "cat"->cat=r.nextString();
                    case "dur"->duration=r.nextLong();
                    case "args"->{r.beginObject();while(r.hasNext()){
                        if("provider".equals(r.nextName()))provider=r.nextString();else r.skipValue();
                    }r.endObject();}
                    default->r.skipValue();
                }
                r.endObject();if("Node".equals(cat)&&"QNNExecutionProvider".equals(provider)&&duration>0)used=true;
            }
            r.endArray();return used;
        }
    }
}
