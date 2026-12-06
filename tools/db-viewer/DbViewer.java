import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import java.security.*;

/** A bounded, read-only viewer of explicitly sanitized Oracle views. */
public class DbViewer {
 static final Map<String,String> TABLES=Map.of("users","LOOQ_USERS","restrooms","LOOQ_RESTROOMS","reservations","LOOQ_RESERVATIONS","audit","LOOQ_AUDIT");
 record Session(String token,Instant expires){}
 static final Map<String,Session> sessions=new ConcurrentHashMap<>();
 static final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
 static String escape(Object x){return x==null?"<span class='null'>NULL</span>":x.toString().replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
 static String field(String json,String name){var m=Pattern.compile("\""+name+"\"\\s*:\\s*\"([^\"]*)\"").matcher(json);return m.find()?m.group(1):"";}
 static String json(String x){return "\""+x.replace("\\","\\\\").replace("\"","\\\"").replace("\r","\\r").replace("\n","\\n")+"\"";}
 static boolean authorized(HttpExchange exchange)throws Exception {
  String basic=exchange.getRequestHeaders().getFirst("Authorization");if(basic==null||!basic.startsWith("Basic "))return false;
  String key=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(basic.getBytes(StandardCharsets.UTF_8)));
  sessions.entrySet().removeIf(e->!Instant.now().isBefore(e.getValue().expires()));
  Session session=sessions.get(key);String api=System.getenv("APP_API_URL");
  if(session==null){String credentials=new String(Base64.getDecoder().decode(basic.substring(6)),StandardCharsets.UTF_8);int colon=credentials.indexOf(':');if(colon<1)return false;
   String body="{\"username\":"+json(credentials.substring(0,colon))+",\"password\":"+json(credentials.substring(colon+1))+"}";
   var response=client.send(HttpRequest.newBuilder(URI.create(api+"/auth/login")).timeout(Duration.ofSeconds(10)).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
   if(response.statusCode()!=200)return false;String token=field(response.body(),"accessToken");if(token.isEmpty())return false;
   session=new Session(token,Instant.now().plusSeconds(300));if(sessions.size()<100)sessions.put(key,session);
  }
  var me=client.send(HttpRequest.newBuilder(URI.create(api+"/auth/me")).timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+session.token()).GET().build(),HttpResponse.BodyHandlers.ofString());
  if(me.statusCode()!=200||!field(me.body(),"ROLE").equals("ADMIN")){sessions.remove(key);return false;}return true;
 }
 static void respond(HttpExchange e,int status,String body)throws Exception{byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.getResponseHeaders().set("Content-Type","text/html; charset=utf-8");e.getResponseHeaders().set("Cache-Control","no-store");e.getResponseHeaders().set("X-Content-Type-Options","nosniff");e.getResponseHeaders().set("X-Frame-Options","DENY");e.getResponseHeaders().set("Content-Security-Policy","default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'");e.sendResponseHeaders(status,bytes.length);e.getResponseBody().write(bytes);e.close();}
 static void handle(HttpExchange e){try{
  if(!e.getRequestMethod().equals("GET")){respond(e,405,"GET only");return;}
  if(!authorized(e)){e.getResponseHeaders().set("WWW-Authenticate","Basic realm=\"LooQ database: existing ADMIN account\", charset=\"UTF-8\"");respond(e,401,"An enabled LooQ ADMIN account is required.");return;}
  Map<String,String> params=new HashMap<>();String query=e.getRequestURI().getRawQuery();if(query!=null)for(String part:query.split("&")){String[] kv=part.split("=",2);if(kv.length==2)params.put(URLDecoder.decode(kv[0],StandardCharsets.UTF_8),URLDecoder.decode(kv[1],StandardCharsets.UTF_8));}
  String name=params.getOrDefault("table","restrooms");String view=TABLES.get(name);if(view==null){respond(e,400,"Unknown table");return;}
  int page=Integer.parseInt(params.getOrDefault("page","0"));if(page<0||page>10000){respond(e,400,"Invalid page");return;}
  StringBuilder html=new StringBuilder("<!doctype html><meta charset='utf-8'><title>LooQ Database Viewer</title><style>body{font:14px system-ui;margin:28px;color:#17233b;background:#f7f9fc}nav a{margin-right:20px}table{border-collapse:collapse;background:white;width:100%;margin-top:20px}th,td{border:1px solid #dce1ea;padding:9px;text-align:left;white-space:nowrap}th{background:#e8eef8}.null{color:#999}main{overflow:auto}h1{font-size:24px}</style><h1>LooQ Database Viewer</h1><p>Read-only sanitized views. No SQL execution, password hashes, refresh secrets or data editing.</p><nav>");
  for(String table:List.of("users","restrooms","reservations","audit"))html.append("<a href='/?table=").append(table).append("'>").append(table).append("</a>");
  html.append("</nav><h2>").append(name).append("</h2><p>UTC server time: ").append(Instant.now()).append(" — page ").append(page+1).append(" — up to 100 rows</p><main><table>");
  try(var c=DriverManager.getConnection(System.getenv("VIEWER_JDBC_URL"),"LOOQ_VIEWER",System.getenv("VIEWER_DB_PASSWORD"));var s=c.prepareStatement("select * from RESTROOM_QUEUE."+view+" order by 1 offset "+(page*100)+" rows fetch next 100 rows only")){
   s.setQueryTimeout(10);try(var r=s.executeQuery()){var meta=r.getMetaData();html.append("<tr>");for(int i=1;i<=meta.getColumnCount();i++)html.append("<th>").append(escape(meta.getColumnLabel(i))).append("</th>");html.append("</tr>");while(r.next()){html.append("<tr>");for(int i=1;i<=meta.getColumnCount();i++)html.append("<td>").append(escape(r.getObject(i))).append("</td>");html.append("</tr>");}}
  }
  html.append("</table></main><p>");if(page>0)html.append("<a href='/?table="+name+"&amp;page="+(page-1)+"'>Previous</a> ");html.append("<a href='/?table="+name+"&amp;page="+(page+1)+"'>Next</a></p>");respond(e,200,html.toString());
 }catch(IllegalArgumentException ex){try{respond(e,400,"Invalid request");}catch(Exception ignored){}}catch(Exception ex){try{respond(e,503,"Viewer temporarily unavailable");}catch(Exception ignored){}}}
 public static void main(String[] args)throws Exception{var server=HttpServer.create(new InetSocketAddress(8082),32);server.createContext("/",DbViewer::handle);server.setExecutor(Executors.newFixedThreadPool(4));server.start();}
}
