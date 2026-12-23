package dev.minecraftmcp;

import java.io.*;
import java.util.*;
import java.nio.file.*;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import static dev.minecraftmcp.MinecraftMcp.*;

final class Schematics {
    record Decoded(Volume volume,String[] palette) {}
    static void run(MinecraftServer server,Call c,String name,Volume volume,Consumer<Decoded> onLoad) {
        String base=str(c.args(),"file",name);
        check(base.matches("[a-zA-Z0-9_-]{1,48}"),"Invalid schematic file stem");
        var file=Path.of("minecraft-mcp",base+".schem");
        boolean save="save".equals(str(c.args(),"op",""));
        if(save)check(volume!=null,"Missing blueprint");
        String[] palette=save?volume.palette.stream().map(BlockStateParser::serialize).toArray(String[]::new):null;
        Thread.startVirtualThread(()->{
            try {
                if(save) {
                    check(volume.x<=65535 && volume.y<=65535 && volume.z<=65535,"Size exceeds schematic dimensions");
                    var root=new CompoundTag();var schema=new CompoundTag();var blocks=new CompoundTag();var colors=new CompoundTag();
                    root.put("Schematic",schema);
                    schema.putInt("Version",3);
                    schema.putInt("DataVersion",SharedConstants.getCurrentVersion().dataVersion().version());
                    schema.putShort("Width",(short)volume.x);schema.putShort("Height",(short)volume.y);schema.putShort("Length",(short)volume.z);
                    schema.putIntArray("Offset",new int[3]);schema.put("Blocks",blocks);
                    blocks.put("Palette",colors);
                    for(int i=0;i<palette.length;i++) {
                        check(!colors.contains(palette[i]),"Repeated palette entry");
                        colors.putInt(palette[i],i);
                    }
                    var bytes=new ByteArrayOutputStream();
                    for(int y=0;y<volume.y;y++)for(int z=0;z<volume.z;z++)for(int x=0;x<volume.x;x++) {
                        int n=volume.cells[x+volume.x*(y+volume.y*z)];
                        while(n>=128) {bytes.write((n&127)|128);n>>>=7;}
                        bytes.write(n);
                    }
                    blocks.putByteArray("Data",bytes.toByteArray());
                    var entries=new ListTag();
                    volume.tags.forEach((index,full)->{
                        var data=full.copy();
                        var row=new CompoundTag();
                        row.putIntArray("Pos",new int[]{index%volume.x,index/volume.x%volume.y,index/volume.x/volume.y});
                        row.putString("Id",data.getString("id").orElseThrow());
                        data.remove("id");row.put("Data",data);entries.add(row);
                    });
                    blocks.put("BlockEntities",entries);
                    var tmp=Files.createTempFile(file.getParent(),"export-", ".tmp");
                    try {
                        NbtIo.writeCompressed(root,tmp);
                        Files.move(tmp,file);
                    } finally {Files.deleteIfExists(tmp);}
                    c.result().complete(Map.of("file",file.toString(),"blocks",volume.cells.length,"blockEntityCount",volume.tags.size()));
                    return;
                }
                check(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&Files.size(file)<=16777216,"Missing or oversized schematic");
                var schema=NbtIo.readCompressed(file,NbtAccounter.create(33554432)).getCompound("Schematic").orElseThrow();
                check(schema.getIntOr("Version",0)==3,"Only Sponge schematic v3");
                var v=new Volume(schema.getShort("Width").orElseThrow()&65535,schema.getShort("Height").orElseThrow()&65535,schema.getShort("Length").orElseThrow()&65535);
                var blocks=schema.getCompound("Blocks").orElseThrow();
                var colors=blocks.getCompound("Palette").orElseThrow();
                check(!colors.isEmpty()&&colors.size()<=4096,"Invalid palette");
                String[] keys=new String[colors.size()];
                for(String key:colors.keySet()) {
                    int i=colors.getInt(key).orElseThrow();
                    check(i>=0&&i<keys.length&&keys[i]==null&&key.length()<=2048,"Expected dense palette");
                    keys[i]=key;
                }
                var bytes=new ByteArrayInputStream(blocks.getByteArray("Data").orElseThrow());
                for(int y=0;y<v.y;y++)for(int z=0;z<v.z;z++)for(int x=0;x<v.x;x++) {
                    int n=0,shift=0,b;
                    do {
                        b=bytes.read();
                        check(b>=0&&shift<=14,"Invalid block data");
                        n|=(b&127)<<shift;
                        shift+=7;
                    }while(b>=128);
                    check(n<keys.length,"Invalid palette index");
                    v.cells[x+v.x*(y+v.y*z)]=n;
                }
                check(bytes.available()==0,"Extra block data");
                if(blocks.contains("BlockEntities")){
                    var entries=blocks.getList("BlockEntities").orElseThrow();
                    for(int i=0;i<entries.size();i++){
                        var row=entries.getCompound(i).orElseThrow();
                        int[] xyz=row.getIntArray("Pos").orElseThrow();
                        check(xyz.length==3 && xyz[0]>=0&&xyz[0]<v.x&&xyz[1]>=0&&xyz[1]<v.y&&xyz[2]>=0&&xyz[2]<v.z,"Invalid block entity coordinates");
                        var tag=row.contains("Data")?row.getCompound("Data").orElseThrow():new CompoundTag();
                        tag.remove("x");tag.remove("y");tag.remove("z");
                        tag.putString("id",row.getString("Id").orElseThrow());
                        v.putTag(xyz[0]+v.x*(xyz[1]+v.y*xyz[2]),tag);
                    }
                }
                server.execute(()->{
                    if(c.expired())return;
                    try {onLoad.accept(new Decoded(v,keys));}catch(Exception e){c.fail(e.toString());}
                });
            }catch(Exception e){c.fail(e.toString());}
        });
    }
}
