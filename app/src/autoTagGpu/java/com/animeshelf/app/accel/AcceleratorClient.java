package com.animeshelf.app.accel;

import android.content.*;
import android.net.Uri;
import android.os.*;
import com.animeshelf.app.AssistEngine;
import java.io.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Small URI/score messages avoid Binder's 1 MB limit. No image tensors cross IPC. */
final class AcceleratorClient implements AutoCloseable {
    private final Context context;
    private final BlockingQueue<Message> replies=new LinkedBlockingQueue<>();
    private final CountDownLatch connected=new CountDownLatch(1);
    private final Messenger receiver=new Messenger(new Handler(Looper.getMainLooper(),message->{replies.offer(Message.obtain(message));return true;}));
    private volatile Messenger remote;
    private volatile boolean dead,cancelled,closed;
    private volatile int pid;
    private boolean bound;
    private int serial;
    private final ServiceConnection connection=new ServiceConnection(){
        @Override public void onServiceConnected(ComponentName name,IBinder binder){
            if(closed)return;remote=new Messenger(binder);connected.countDown();
        }
        @Override public void onServiceDisconnected(ComponentName name){dead=true;connected.countDown();}
        @Override public void onBindingDied(ComponentName name){dead=true;connected.countDown();}
        @Override public void onNullBinding(ComponentName name){dead=true;connected.countDown();}
    };
    AcceleratorClient(Context c,AssistEngine engine,String backend,int threads,boolean allowCompile,BooleanSupplier stopped)throws Exception{
        context=c.getApplicationContext();
        try{
            bound=context.bindService(new Intent(context,AcceleratorService.class),connection,Context.BIND_AUTO_CREATE|Context.BIND_IMPORTANT);
            if(!bound)throw new IOException("无法启动独立加速进程");
            long deadline=SystemClock.elapsedRealtime()+15_000;
            while(!connected.await(200,TimeUnit.MILLISECONDS)){check(stopped);if(SystemClock.elapsedRealtime()>deadline)throw new IOException("加速进程连接超时");}
            check(stopped);Bundle hello=request(AcceleratorService.HELLO,new Bundle(),10_000,stopped);pid=hello.getInt("pid");
            if(pid<=0||pid==android.os.Process.myPid())throw new IOException("加速进程隔离检查失败");
            Bundle args=new Bundle();args.putString("backend",backend);args.putString("engine",engine.id);args.putInt("threads",threads);
            args.putBoolean("allowCompile",allowCompile);
            request(AcceleratorService.OPEN,args,allowCompile?180_000:45_000,stopped);
        }catch(Exception|LinkageError|OutOfMemoryError error){close();throw error;}
    }
    byte[] sample(int sample,BooleanSupplier stopped)throws Exception{
        Bundle args=new Bundle();args.putInt("sample",sample);
        byte[] scores=request(AcceleratorService.SAMPLE,args,45_000,stopped).getByteArray("scores");
        if(scores==null)throw new IOException("加速模型未返回测速结果");
        return scores;
    }
    byte[] infer(Uri uri,BooleanSupplier stopped)throws Exception{
        return inferResult(uri,stopped).scores();
    }
    com.animeshelf.app.TagInference.Result inferResult(Uri uri,BooleanSupplier stopped)throws Exception{
        Bundle args=new Bundle();args.putString("uri",uri.toString());
        Bundle reply=request(AcceleratorService.INFER,args,45_000,stopped);
        byte[] scores=reply.getByteArray("scores");
        if(scores==null)throw new IOException("加速模型未返回识别结果");
        return new com.animeshelf.app.TagInference.Result(scores,reply.getByteArray("candidate"));
    }
    private Bundle request(int what,Bundle data,long timeout,BooleanSupplier stopped)throws Exception{
        check(stopped);Messenger target=remote;if(target==null)throw new IOException("加速进程已退出");
        int id=++serial;Message message=Message.obtain(null,what,id,0);message.replyTo=receiver;message.setData(data);target.send(message);
        long deadline=SystemClock.elapsedRealtime()+timeout;
        while(true){
            check(stopped);Message result=replies.poll(200,TimeUnit.MILLISECONDS);
            if(result!=null&&result.arg1==id){Bundle values=result.getData();String error=values.getString("error");
                if(error!=null)throw new IOException(error);return values;}
            if(SystemClock.elapsedRealtime()>deadline)throw new IOException("加速驱动响应超时，已回退 CPU");
        }
    }
    private void check(BooleanSupplier stopped)throws IOException{
        if(cancelled||closed||stopped.getAsBoolean())throw new IOException("识别已暂停");
        if(dead)throw new IOException("独立加速进程意外退出，已回退 CPU");
    }
    void cancel(){cancelled=true;kill();}
    private void kill(){Messenger r=remote;int process=pid;if(process>0&&process!=android.os.Process.myPid()&&r!=null&&r.getBinder().isBinderAlive())android.os.Process.killProcess(process);}
    @Override public synchronized void close(){
        if(closed)return;closed=true;
        Messenger target=remote;CountDownLatch exited=new CountDownLatch(1);
        if(target!=null)try{target.getBinder().linkToDeath(exited::countDown,0);}catch(RemoteException dead){exited.countDown();}
        kill();
        if(target!=null&&pid>0)try{exited.await(1500,TimeUnit.MILLISECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        if(bound){bound=false;try{context.unbindService(connection);}catch(IllegalArgumentException ignored){}}
        remote=null;replies.clear();
    }
}
