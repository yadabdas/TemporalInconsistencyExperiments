import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.client5.http.async.methods.*;
import org.apache.hc.client5.http.config.*;
import org.apache.hc.client5.http.impl.async.*;
import org.apache.hc.client5.http.impl.nio.*;
import org.apache.hc.core5.http2.HttpVersionPolicy;
import org.apache.hc.core5.reactor.*;
import org.apache.hc.core5.util.Timeout;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.util.Callback;

public class Probe {
    static final Map<Object,String> stages = Collections.synchronizedMap(new IdentityHashMap<>());
    static final Queue<String> trace = new ConcurrentLinkedQueue<>();
    static final String mode = System.getProperty("mode","stock");
    static volatile boolean recording;
    static volatile long start;
    static volatile String selected;
    public static void log(String event) {
        if (recording) trace.add((System.nanoTime()-start)/1000+" "+Thread.currentThread().getName()+" "+event);
    }
    public static void tag(Object obj,String stage) {
        stages.put(obj,stage);
        log("return "+stage+" #"+System.identityHashCode(obj));
    }
    public static void write(AtomicReference<Object> ref,Object value) {
        String prev=stages.get(ref.get()), next=stages.get(value);
        // Single HTTP/1.1 exchange only. Test whether preventing the late overwrite changes cancellation.
        if (mode.equals("guard") && "execute".equals(prev) && !"execute".equals(next)) {
            log("skip "+next);
            return;
        }
        ref.set(value);
        log("set "+prev+" -> "+next+" #"+System.identityHashCode(value));
    }
    public static void target(Object obj) {
        selected=stages.get(obj);
        log("target "+selected+" #"+System.identityHashCode(obj));
    }
    public static void result(boolean value,String label) {log(label+" returned "+value);}

    static volatile CountDownLatch arrived, resume;
    static volatile int warmPort, testPort;
    static void trial(String url,boolean reuse,int n) throws Exception {
        arrived=new CountDownLatch(1);
        resume=new CountDownLatch(1);
        var pool=PoolingAsyncClientConnectionManagerBuilder.create().setMaxConnTotal(1).setMaxConnPerRoute(1)
                .setDefaultConnectionConfig(ConnectionConfig.custom().setSocketTimeout(Timeout.ofSeconds(6)).build()).build();
        var disconnected=new CountDownLatch(1);
        var listener = new IOSessionListener() {
            public void connected(IOSession s) {log("connected");}
            public void disconnected(IOSession s) {log("disconnected"); disconnected.countDown();}
            public void startTls(IOSession s) {}
            public void inputReady(IOSession s) {}
            public void outputReady(IOSession s) {}
            public void timeout(IOSession s) {log("timeout");}
            public void exception(IOSession s,Exception e) {log(e.toString());}
        };
        try(var client=HttpAsyncClients.custom().setConnectionManager(pool).setIOSessionListener(listener)
                .setVersionPolicy(HttpVersionPolicy.FORCE_HTTP_1).disableAutomaticRetries().disableRedirectHandling()
                .setDefaultRequestConfig(RequestConfig.custom().setHardCancellationEnabled(true).build()).build()) {
            client.start();
            if (reuse) {
                client.execute(SimpleHttpRequests.get(url+"warm"),null).get(5,TimeUnit.SECONDS);
                long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while(pool.getTotalStats().getAvailable()!=1 && System.nanoTime()<limit) Thread.sleep(2);
                if(pool.getTotalStats().getAvailable()!=1) throw new AssertionError("warmup");
            }
            selected="unmodified";
            trace.clear();
            start=System.nanoTime();
            recording=true;
            var future=client.execute(SimpleHttpRequests.get(url+"hold"),null);
            if(!arrived.await(5,TimeUnit.SECONDS) || (reuse && testPort!=warmPort)) throw new AssertionError("arrival");
            Thread.sleep(50);
            log("cancel(true)");
            boolean cancelled=future.cancel(true);
            if(!cancelled || !future.isCancelled()) throw new AssertionError("cancel");
            Thread.sleep(120);
            var stats=pool.getTotalStats();
            boolean closed=disconnected.getCount()==0;
            log("before Jetty response "+stats);
            resume.countDown();
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(pool.getTotalStats().getLeased()>0 && System.nanoTime()<end) Thread.sleep(2);
            if(pool.getTotalStats().getLeased()>0) throw new AssertionError("leak");
            recording=false;
            System.out.printf("RESULT,%s,%s,%d,%s,%s,%d,%s,%d%n",mode,reuse?"reuse":"fresh",n,selected,
                    cancelled,stats.getLeased(),closed,pool.getTotalStats().getAvailable());
            trace.forEach(System.out::println);
        } finally {resume.countDown();recording=false;}
    }
    public static void main(String[] args) throws Exception {
        var server=new Server(new java.net.InetSocketAddress("127.0.0.1",0));
        server.setHandler(new Handler.Abstract(){
            public boolean handle(Request req,Response response,Callback cb) throws Exception {
                if(req.getHttpURI().getPath().equals("/warm")) warmPort=Request.getRemotePort(req);
                else {
                    testPort=Request.getRemotePort(req);
                    var gate=resume;
                    log("Jetty received request");
                    arrived.countDown();
                    if(!gate.await(5,TimeUnit.SECONDS))throw new TimeoutException();
                }
                response.setStatus(200);
                response.write(true,java.nio.ByteBuffer.wrap(new byte[]{1}),cb);
                return true;
            }
        });
        server.start();
        try{
            var url="http://127.0.0.1:"+((ServerConnector)server.getConnectors()[0]).getLocalPort()+"/";
            for(int i=1;i<=Integer.parseInt(args[0]);i++){
                trial(url,false,i);
                trial(url,true,i);
            }
        } finally {server.stop();}
    }
}
