package com.animeshelf.app;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class VaultBatch {
    static final int SIZE=64;
    private static final int THREADS=Math.max(2,Math.min(4,Runtime.getRuntime().availableProcessors()-1));
    private static final ExecutorService WORK=Executors.newFixedThreadPool(THREADS,task->new Thread(task,"AnimeShelf-VaultCrypto"));

    interface Work<T,R>{R run(T item)throws Exception;}
    record Result<T>(T value,Exception error) {}

    static <T,R> List<Result<R>> run(List<T> items,Work<T,R> worker)throws Exception{
        List<Callable<Result<R>>> jobs=new ArrayList<>(items.size());
        for(T item:items)jobs.add(()->{
            try{return new Result<>(worker.run(item),null);}
            catch(Exception failure){return new Result<>(null,failure);}
        });
        List<Result<R>> results=new ArrayList<>(items.size());
        for(Future<Result<R>> future:WORK.invokeAll(jobs))results.add(future.get());
        return results;
    }

    private VaultBatch(){}
}
