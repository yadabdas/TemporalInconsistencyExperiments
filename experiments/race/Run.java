import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.net.*;
import java.util.regex.*;
import java.time.*;
class Run {
 static String id=UUID.randomUUID().toString();
 static Map<String,Process> clients=new LinkedHashMap<>();
 static Map<String,String> metrics=new HashMap<>();
 static PrintWriter log=new PrintWriter(System.out,true),pool,tcp;
 static int read=-1,round;
 static long zero;
 static long ms(){return (System.nanoTime()-zero)/1000000;}
 static Process start(String name,boolean ka) throws Exception{
  boolean server=name.equals("jetty");
  Files.writeString(Path.of(name+".json"),"""
  {"tcp":{"lingerSeconds":%d,"keepAlive":%s,"keepIdleSeconds":1,"keepIntervalSeconds":1,"keepCount":3},
  "http":{"socketReadMs":%d,"responseMs":%d,"keepAliveMs":15000},
  "pool":{"maxTotal":1,"maxPerRoute":1,"acquireMs":800,"evictIdleMs":%d},
  "reactor":{"selectIntervalMs":50},"app":{"mode":"DELAYED","responseMs":600,"deadlineMs":%d},
  "telemetry":{"directory":".","rotation":"DAY"}}
  """.formatted(read,ka,server?30000:6000,name.endsWith("response")?1500:0,name.contains("-fresh-")?400:4000,name.endsWith("deadline")?1500:0));
  return new ProcessBuilder("java","-Dprobe="+(server?"server":name.split("-")[1]),"-Xmx128m","-XX:ActiveProcessorCount=4","-cp",server?"/classes:/old/*":(name.contains("-stock-")?"":name.contains("-trace-")?"/trace:":"/forced:")+"/classes:/next/*","temporal.launcher."+(server?"Server":"Client")+"Main","--instance="+name,"--experiment="+id,"--config="+name+".json","--port=18080","--url=http://127.0.0.1:18080/","--implementation="+name.split("-")[0],"--count=0","--jmx=0","--metrics=0").redirectErrorStream(true).redirectOutput(new File(name+".log")).start();
 }
 interface Test{boolean ok()throws Exception;}
 static void until(Test t)throws Exception{
  long end=ms()+90000;
  while(!t.ok()){if(ms()>end)throw new IOException("wait expired");Thread.sleep(10);}
 }
 static void ready(String name)throws Exception{
  until(()->{
   for(String s:Files.readAllLines(Path.of(name+".log")))if(s.startsWith("READY ") && s.split(" ").length>=6){
    metrics.put(name,"http://127.0.0.1:"+s.split(" ")[3]+"/metrics");return true;}
   return false;});
 }
 static int count(String n,String type)throws Exception{
  int num=0;
  try(var files=Files.newDirectoryStream(Path.of(n),"*.jsonl")){
   for(Path p:files)for(String line:Files.readAllLines(p))if(line.contains("\"type\":\""+type+"\""))num++;
  }catch(NoSuchFileException e){}
  return num;
 }
 static void burst(int size)throws Exception{
  for(Process p:clients.values()){var o=p.getOutputStream();o.write("\n".repeat(size).getBytes());o.flush();}
 }
 static boolean done(int n)throws Exception{
  for(String name:clients.keySet())if(count(name,"callerComplete")<n)return false;
  return true;
 }
 static void filter(String args)throws Exception{
  Process p=new ProcessBuilder(("iptables-legacy "+args).split(" ")).redirectErrorStream(true).start();
  String s=new String(p.getInputStream().readAllBytes());
  if(!s.isEmpty())log.println(s);
  if(p.waitFor()!=0)throw new IOException(args);
 }
 static void snap()throws Exception{
  for(String n:clients.keySet()){
   String body;
   try(var in=URI.create(metrics.get(n)).toURL().openStream()){body=new String(in.readAllBytes());}
   String row=n+","+round+","+ms();
   for(String k:List.of("leased","pending","available")){
    var m=Pattern.compile("(?m)^pool_"+k+"\\{[^}]*\\}\\s+([0-9.]+)").matcher(body);
    if(!m.find())throw new IOException(k);
    row+=","+m.group(1);
   }pool.println(row);
  }
  tcp.println("sample "+read+" "+round+" "+ms()+" "+Instant.now());
  for(String f:List.of("tcp","tcp6"))for(String line:Files.readAllLines(Path.of("/proc/net/"+f)))if(line.contains(":46A0"))tcp.println(read+" "+round+" "+ms()+" "+line);
 }
 public static void main(String[] args)throws Exception{
  pool=new PrintWriter("pool.csv");pool.println("client,round,ms,leased,pending,available");tcp=new PrintWriter("sockets.txt");
  Process server=start("jetty",false);
  try{
   ready("jetty");
   for(int readLoop: new int[]{-1}){
    read=readLoop;
    for(String ver:List.of("stock","trace","delay","guard"))for(boolean ka:List.of(false,true)){
     for(String policy:List.of("fresh")){String n="async-"+ver+"-"+policy+"-"+ka+"-deadline";clients.put(n,start(n,ka));}}
    for(String n:clients.keySet())ready(n);
    int warm=0;
    do {
     final int target=++warm;
     burst(1);until(()->done(target));Thread.sleep(150);
     round=0;zero=System.nanoTime();snap();
     if(warm==3)break;
    } while(warm<2 || clients.keySet().stream().anyMatch(name->{
     try{return count(name,"responseHeaders")<1;}catch(Exception ex){throw new RuntimeException(ex);}
    }));
    log.println("warm "+read+" "+warm);
    for(round=1;round<=20;round++){
     Thread.sleep(1100);int base=warm+(round-1)*2,arr=count("jetty","requestArrival");
     zero=System.nanoTime();log.println("start "+read+" "+round+" "+Instant.now());
     burst(1);until(()->count("jetty","requestArrival")>=arr+8);
     Thread.sleep(80);
     filter("-A OUTPUT -o lo -p tcp --sport 18080 -j DROP");
     filter("-A OUTPUT -o lo -p tcp --dport 18080 -j DROP");
     log.println("drop "+ms()+" "+Instant.now());
     
     while(ms()<6800 || !done(base+1)){snap();Thread.sleep(80);if(ms()>8500)throw new IOException("stuck");}
     snap();filter("-nvxL OUTPUT");
     filter("-F OUTPUT");log.println("restore "+ms()+" "+Instant.now());
     burst(1);Thread.sleep(200);snap();until(()->done(base+2));snap();
     pool.flush();tcp.flush();log.println("recovered "+ms()+" "+Instant.now());
    }
    for(Process p:clients.values())p.getOutputStream().close();
    for(Process p:clients.values())p.waitFor();
    clients.clear();
   }
   log.println("COMPLETE");
  }finally{
   pool.close();tcp.close();
   for(Process p:clients.values())p.destroyForcibly();
   server.destroy();server.waitFor();
  }
 }
}
