package dev.minecraftmcp;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class FakeGame {
    public static void main(String[] args)throws Exception{
        var dir=PrivateDir.open(Path.of("minecraft-mcp"));
        PrivateDir.open(dir);
        try(var channel=FileChannel.open(Files.createTempFile(dir,"history-",".bin"),
                StandardOpenOption.READ,StandardOpenOption.WRITE,StandardOpenOption.DELETE_ON_CLOSE)){channel.write(UTF_8.encode("x"));}
        try(var left=Files.newDirectoryStream(dir,"history-*")){if(left.iterator().hasNext())throw new IOException("Scratch file left behind");}
        try(var door=Endpoint.open(dir,Boolean.parseBoolean(args[2]))){
            var server=door.server;
            PrivateDir.announce(Path.of(args[0]),Path.of(""));
            var entry=PrivateDir.announce(Path.of(args[0]),Path.of(""));
            System.out.println(entry.getFileName());
            while(true){
                var client=server.accept();
                Thread.startVirtualThread(()->{
                    try(client){
                        if(!door.admits(client))return;
                        var in=new DataInputStream(Channels.newInputStream(client));
                        var out=new DataOutputStream(Channels.newOutputStream(client));
                        send(out,0,"{\"protocol\":3,\"version\":\"fake\",\"world\":\""+args[1]+"\",\"proof\":\""+door.proof+"\"}");
                        while(true){
                            int size=in.readInt(),id=in.readInt();
                            in.readByte();
                            send(out,id,"{\"world\":\""+args[1]+"\",\"received\":"+new String(in.readNBytes(size),UTF_8)+"}");
                        }
                    }catch(IOException closed){}
                });
            }
        }
    }
    private static void send(DataOutputStream out,int id,String body)throws IOException{
        var bytes=body.getBytes(UTF_8);
        out.writeInt(bytes.length);out.writeInt(id);out.writeByte(0);out.write(bytes);out.flush();
    }
}
