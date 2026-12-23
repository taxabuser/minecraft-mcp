package dev.minecraftmcp;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import static java.nio.charset.StandardCharsets.US_ASCII;

final class Endpoint implements Closeable {
    private static final int SECRET=64;
    final ServerSocketChannel server;
    final String proof;
    private final byte[] key;
    private final Path file;

    private Endpoint(ServerSocketChannel server,Path file,String key,String proof){
        this.server=server;this.file=file;this.proof=proof;
        this.key=key==null?null:key.getBytes(US_ASCII);
    }
    static Endpoint open(Path dir,boolean port)throws IOException{
        Path socket=dir.resolve("v3.sock"),door=dir.resolve("v3.port");
        Files.deleteIfExists(socket);
        Files.deleteIfExists(door);
        var server=ServerSocketChannel.open(port?StandardProtocolFamily.INET:StandardProtocolFamily.UNIX);
        try{
            if(!port){
                server.bind(UnixDomainSocketAddress.of(PrivateDir.address(socket)),64);
                return new Endpoint(server,socket,null,null);
            }
            server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),0),64);
            String key=secret(),proof=secret();
            var next=Files.createTempFile(dir,"port-",".tmp");
            try{
                Files.writeString(next,"{\"port\":"+((InetSocketAddress)server.getLocalAddress()).getPort()+",\"key\":\""+key+"\",\"proof\":\""+proof+"\"}");
                Files.move(next,door);
            }finally{Files.deleteIfExists(next);}
            return new Endpoint(server,door,key,proof);
        }catch(IOException|RuntimeException e){server.close();throw e;}
    }
    private static String secret(){
        var bytes=new byte[SECRET/2];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    boolean admits(SocketChannel client)throws IOException{
        if(key==null)return true;
        client.setOption(StandardSocketOptions.TCP_NODELAY,true);
        var given=ByteBuffer.allocate(SECRET);
        while(given.hasRemaining())if(client.read(given)<0)return false;
        return MessageDigest.isEqual(key,given.array());
    }
    public void close()throws IOException{
        try{server.close();}finally{Files.deleteIfExists(file);}
    }
}
