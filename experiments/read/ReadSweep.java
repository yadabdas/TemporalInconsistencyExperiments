import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import temporal.management.ControlMBean;
import javax.management.*;
import javax.management.remote.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.nio.file.*;
import java.io.*;

class ReadSweep {
    static final String run=UUID.randomUUID().toString();
    static final Path dir=Path.of("events/read-idle-"+run.substring(0,8));
    static final List<Process> processes=new ArrayList<>();
    static final ObjectMapper json=new ObjectMapper();
    static final Map<String,ControlMBean> controls=new LinkedHashMap<>();
    static final List<JMXConnector> jmx=new ArrayList<>();
    static final Map<String,OutputStream> clients=new LinkedHashMap<>();
    static int port;
    static int submitted;
    static PrintWriter stats;

    static void start(String name,int evict) throws Exception {
        boolean server=name.equals("jetty");
        String startConfig="""
            {"http":{"requestIdleMs":500,"connectionIdleMs":1000,"responseMs":500,"socketReadMs":500},
             "pool":{"maxTotal":4,"maxPerRoute":4,"acquireMs":800,"evictIdleMs":%d},
             "app":{"mode":"DELAYED","responseMs":2600,"closeAfterResponse":true},
             "reactor":{"selectIntervalMs":50},"telemetry":{"rotation":"DAY","directory":"."}}
            """.formatted(evict);
        Files.writeString(dir.resolve(name+".json"),startConfig);
        Path log=dir.resolve(name+".log");
        Process p=new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-cp",Files.readString(Path.of("build/sample/cp.txt")),
            "temporal.launcher."+(server?"Server":"Client")+"Main","--instance="+name,"--jmx=0","--metrics=0","--port=0",
            "--config="+name+".json","--experiment="+run,"--implementation="+name.split("-")[0],
            "--url=http://127.0.0.1:"+port+"/","--count=0")
            .directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        processes.add(p);
        for(int i=0;i<600&&p.isAlive();i++){
            for(String line:Files.readAllLines(log)) if(line.startsWith("READY ")&&line.endsWith(run)){
                var fields=line.split(" ");
                if(server) port=Integer.parseInt(fields[2]); else clients.put(name,p.getOutputStream());
                var conn=JMXConnectorFactory.connect(new JMXServiceURL(fields[4]));
                jmx.add(conn);
                controls.put(name,JMX.newMBeanProxy(conn.getMBeanServerConnection(),new ObjectName("temporal:type=Control"),ControlMBean.class));
                return;
            }
            Thread.sleep(50);
        }
        throw new IOException(Files.readString(log));
    }
    static void configure(int read,int response,int deadline,int jettyIdle,boolean idleTest) throws Exception {
        for(var entry:controls.entrySet()){
            var control=entry.getValue();
            var tree=(ObjectNode)json.readTree(control.getConfiguration());
            tree.put("version",control.getVersion()+1);
            var http=(ObjectNode)tree.get("http");
            var app=(ObjectNode)tree.get("app");
            if(entry.getKey().equals("jetty")){
                http.put("requestIdleMs",jettyIdle);
                app.put("mode",idleTest?"IMMEDIATE":"DELAYED").put("closeAfterResponse",!idleTest);
            } else {
                http.put("responseMs",response).put("socketReadMs",read);
                app.put("deadlineMs",deadline);
            }
            control.replace(tree.toString());
        }
    }
    static void burst(int n)throws Exception{
        for(var out:clients.values()){out.write("\n".repeat(n).getBytes());out.flush();}
        submitted+=n;
    }
    static void phase(String name,int read,int response,int deadline,int jettyIdle,boolean idle) throws Exception {
        configure(read,response,deadline,jettyIdle,idle);
        long version=controls.get("jetty").getVersion();
        System.out.println(version+" "+name+" started");
        for(int round=0;round<=4;round++){
            long start=System.nanoTime();
            burst(4);
            if(!idle){Thread.sleep(120);burst(2);}
            int drained=0;
            while(true){
                long ms=(System.nanoTime()-start)/1000000L;
                boolean done=true;
                for(var client:clients.keySet()){
                    String s=controls.get(client).getStatistics();
                    stats.printf("%s,%d,%d,%s,%d,\"%s\"%n",name,version,round,client,ms,s);
                    done &= s.startsWith("completed="+submitted+" ") && s.contains("leased: 0") && s.contains("pending: 0") && s.contains("available: 0");
                }
                stats.flush();
                if(done)drained++;else drained=0;
                if(drained>=2)break;
                if(ms>9000)throw new IOException("not drained, see pool.csv");
                Thread.sleep(50);
            }
        }
        Thread.sleep(idle?200:3000);
        System.out.println(name+" drained, requests per client "+submitted);
    }
    public static void main(String[] args)throws Exception{
        Files.createDirectories(dir);
        Files.writeString(Path.of("build/sample/read-last"),dir.toString());
        System.out.println(dir);
        try(var writer=new PrintWriter(dir.resolve("pool.csv").toFile())){
            stats=writer;
            stats.println("scenario,version,round,client,elapsed_ms,stats");
            start("jetty",3000);
            for(String impl:List.of("classic","async"))for(int ms:List.of(200,3000))start(impl+"-"+ms,ms);
            phase("matched",500,500,0,500,false);
            phase("long-read",2000,500,0,500,false);
            phase("deadline",2000,0,500,500,false);
            phase("read-only",2000,0,0,500,false);
            phase("short-control",500,0,0,4000,false);
            phase("long-control",2000,0,0,4000,false);
            phase("idle",2000,500,0,500,true);
        }finally{
            for(var c:jmx)try{c.close();}catch(Exception e){}
            for(var p:processes.reversed()){
                if(p==processes.getFirst())p.destroy();else p.getOutputStream().close();
                if(!p.waitFor(6,TimeUnit.SECONDS))p.destroyForcibly().waitFor();
            }
        }
    }
}
