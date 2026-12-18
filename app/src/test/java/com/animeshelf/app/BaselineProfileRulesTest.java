package com.animeshelf.app;

import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import org.junit.Test;
import static org.junit.Assert.*;

/** Keep exact human-readable ART rules tied to the compiled code before R8 rewrites names. */
public class BaselineProfileRulesTest {
    @Test public void allCuratedDescriptorsResolve() throws Exception {
        Path file=Path.of("src","main","baseline-prof.txt");
        if (!Files.exists(file)) file=Path.of("app").resolve(file);
        var seen=new HashSet<String>();
        ClassLoader loader=BaselineProfileRulesTest.class.getClassLoader();
        for (String line:Files.readAllLines(file)) {
            String rule=line.trim();
            if (rule.isEmpty() || rule.startsWith("#")) continue;
            assertTrue(rule,seen.add(rule));
            int start=rule.indexOf('L'),end=rule.indexOf(';');
            assertTrue(rule,start>=0 && end>start && rule.substring(0,start).matches("[HSP]*"));
            String className=rule.substring(start+1,end).replace('/','.');
            Class<?> type=Class.forName(className,false,loader);
            if (rule.length()==end+1) continue;
            assertTrue(rule,rule.startsWith("->",end+1));
            int parameters=rule.indexOf('(',end+3);
            String method=rule.substring(end+3,parameters);
            String descriptor=rule.substring(parameters);
            // Check return type too, including covariant returns and generated bridge methods.
            boolean resolved=false;
            for (var m:type.getDeclaredMethods()) {
                if (!m.getName().equals(method)) continue;
                var signature=MethodType.methodType(m.getReturnType(),m.getParameterTypes());
                if (signature.toMethodDescriptorString().equals(descriptor)) {
                    resolved=true;
                    break;
                }
            }
            assertTrue("Stale ART rule: "+rule,resolved);
        }
        assertFalse(seen.isEmpty());
    }
}
