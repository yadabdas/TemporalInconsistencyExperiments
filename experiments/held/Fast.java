import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.apache.hc.client5.http.async.methods.*;
import org.apache.hc.client5.http.config.*;
import org.apache.hc.client5.http.impl.async.*;
import org.apache.hc.client5.http.impl.nio.*;
import org.apache.hc.core5.http2.HttpVersionPolicy;
import org.apache.hc.core5.util.*;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.util.Callback;

public class Fast {
    static class Round {
        CountDownLatch arrive=new CountDownLatch(1),finish=new CountDownLatch(1);
    }
    static volatile Round current;
    static int port;
    public static void main(String[] args) throws Exception {
        Server server=new Server(new InetSocketAddress("127.0.0.1",0));
        server.setHandler(new Handler.Abstract(){
            public boolean handle(Request req,Response res,Callback cb)throws Exception {
                Round r=current;
                r.arrive.countDown();
                if(!r.finish.await(4,TimeUnit.SECONDS))throw new TimeoutException();
                res.setStatus(200);
                res.write(true,java.nio.ByteBuffer.wrap(new byte[]{1}),cb);
                return true;
            }
        });
        server.start();
        port=((ServerConnector)server.getConnectors()[0]).getLocalPort();
        var pool=PoolingAsyncClientConnectionManagerBuilder.create().setMaxConnTotal(1).setMaxConnPerRoute(1)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setSocketTimeout(Timeout.ofSeconds(6)).build()).build();
        try(var c=HttpAsyncClients.custom().setConnectionManager(pool).setVersionPolicy(HttpVersionPolicy.FORCE_HTTP_1)
                .disableAutomaticRetries().disableRedirectHandling()
                .setDefaultRequestConfig(RequestConfig.custom().setHardCancellationEnabled(true).build()).build()){
            c.start();
            for(int i=0;i<Integer.parseInt(args[0]);i++){
                pool.closeIdle(TimeValue.ZERO_MILLISECONDS);
                if(pool.getTotalStats().getAvailable()!=0 || pool.getTotalStats().getLeased()!=0)throw new AssertionError("pool not empty");
                current=new Round();
                var request=SimpleHttpRequests.get("http://127.0.0.1:"+port+"/"+i);
                long start=System.nanoTime();
                var f=java.util.concurrent.CompletableFuture.supplyAsync(()->c.execute(request,null),Thread::startVirtualThread).get();
                if(!current.arrive.await(4,TimeUnit.SECONDS))throw new AssertionError("arrival");
                Thread.sleep(5);
                var field=f.getClass().getDeclaredField("dependencyRef");
                field.setAccessible(true);
                Object target=((AtomicReference<?>)field.get(f)).get();
                long cancel=System.nanoTime();
                boolean accepted=f.cancel(true);
                long end=System.nanoTime()+100_000_000;
                while(pool.getTotalStats().getLeased()!=0 && System.nanoTime()<end)Thread.sleep(1);
                int leased=pool.getTotalStats().getLeased();
                long sample=System.nanoTime();
                current.finish.countDown();
                System.out.println("ROW "+i+" "+start+" "+cancel+" "+sample+" "+target.getClass().getName()+" "+System.identityHashCode(target)+" "+accepted+" "+leased);
                end=System.nanoTime()+2_000_000_000L;
                while(pool.getTotalStats().getLeased()!=0 && System.nanoTime()<end)Thread.sleep(1);
            }
        } finally {server.stop();}
    }
}
