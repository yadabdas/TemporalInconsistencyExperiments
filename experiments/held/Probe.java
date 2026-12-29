import java.util.concurrent.atomic.*;
import org.apache.hc.core5.concurrent.*;
import org.apache.hc.client5.http.async.AsyncExecRuntime;
import org.apache.hc.client5.http.protocol.HttpClientContext;
public final class Probe {
 static final String mode=System.getProperty("probe");
 record Ev(long t,long thread,String op,Object obj) {}
 static final Ev[] buf=new Ev[60000];
 static final AtomicInteger cursor=new AtomicInteger();
 static {Runtime.getRuntime().addShutdownHook(new Thread(Probe::dump));}
 static void dump(){
   var tags=new java.util.IdentityHashMap<Object,String>();
   for(Ev e:buf) if(e!=null && e.obj()!=null && java.util.Set.of("execute","acquireEndpoint","connectEndpoint").contains(e.op()))tags.put(e.obj(),e.op());
   for(Ev e:buf)if(e!=null)System.out.println("TRACE "+e.t()+" "+e.thread()+" "+e.op()+" "+System.identityHashCode(e.obj())+" "+tags.getOrDefault(e.obj(),e.obj()==null?"-":e.obj().getClass().getSimpleName()));
 }
 public static void tag(Object obj,String name){
    var e=new Ev(System.nanoTime(),Thread.currentThread().threadId(),name,obj);
    buf[cursor.getAndIncrement()]=e;
 }
 public static void log(String name){tag(null,name);}
 public static void target(Object obj){tag(obj,"target");}
 public static void result(boolean b,String name){log(name+".result."+b);}
 public static void write(AtomicReference<Object> ref,Object value) {
    ref.set(value);
    tag(value,"set");
 }
 public static void connect(CancellableDependency outer,AsyncExecRuntime runtime,HttpClientContext ctx,FutureCallback<AsyncExecRuntime> cb){
    CancellableDependency slot=outer;
    if(mode.equals("guard")){
      slot=new ComplexCancellable();
      outer.setDependency(slot);
    }
    Cancellable c=runtime.connectEndpoint(ctx,cb);
    try {Thread.sleep(30);}catch(InterruptedException e){Thread.currentThread().interrupt();}
    slot.setDependency(c);
    tag(c,"lateRegistration");
 }
}
