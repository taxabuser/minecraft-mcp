package dev.minecraftmcp;

import java.io.*;
import java.nio.file.*;
import java.nio.*;
import java.util.*;
import net.minecraft.nbt.*;
import java.nio.channels.FileChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

final class Journal implements Closeable {
    private final FileChannel channel;
    private final ByteBuffer page=ByteBuffer.allocate(65536);
    private int first;
    int count;
    final String dimension;
    final Set<Long> chunks=new LinkedHashSet<>();
    private boolean sealed;
    private FileChannel payload;
    private final Map<Integer,Long> offsets=new HashMap<>();

    void addData(BlockPos p, BlockState before, BlockState after, CompoundTag oldTag, CompoundTag newTag)throws IOException {
        if(payload==null) {
            payload=scratch("nbt-");
        }
        var tags=new CompoundTag();
        if(oldTag!=null)tags.put("before",oldTag);
        if(newTag!=null)tags.put("after",newTag);
        long offset=payload.position();
        MinecraftMcp.check(offset<67108864L,"History NBT limit reached");
        var data=new ByteArrayOutputStream();
        NbtIo.write(tags,new DataOutputStream(data));
        var record=ByteBuffer.allocate(4+data.size()).putInt(data.size()).put(data.toByteArray()).flip();
        while(record.hasRemaining())payload.write(record);
        offsets.put(count,offset);
        add(p,before,after);
    }

    Journal(String dimension) throws IOException {
        this.dimension=dimension;
        channel=scratch("history-");
    }
    // The system removes the file with the last handle. Deleting an open file by path fails on Windows.
    private static FileChannel scratch(String prefix)throws IOException {
        return FileChannel.open(Files.createTempFile(Path.of("minecraft-mcp"),prefix,".bin"),
            StandardOpenOption.READ,StandardOpenOption.WRITE,StandardOpenOption.DELETE_ON_CLOSE);
    }
    private static ByteBuffer read(FileChannel from,long offset,int size)throws IOException {
        var out=ByteBuffer.allocate(size);
        while(out.hasRemaining())if(from.read(out,offset+out.position())<0)throw new EOFException("History truncated");
        return out.flip();
    }
    void add(BlockPos p,BlockState before,BlockState after)throws IOException {
        if(chunks.size()<=256)chunks.add(BlockPos.asLong(p.getX()>>4,0,p.getZ()>>4));
        if(!page.hasRemaining()) flush();
        page.putLong(p.asLong()).putInt(Block.getId(before)).putInt(Block.getId(after));
        count++;
    }
    private void flush()throws IOException {
        page.flip();
        while(page.hasRemaining())channel.write(page);
        page.clear();
    }
    void seal()throws IOException {
        if(!sealed) {flush();sealed=true;first=-1;}
    }
    record Entry(BlockPos pos,BlockState expected,BlockState target,CompoundTag expectedTag,CompoundTag targetTag) {}
    Entry last()throws IOException {
        seal();
        int i=count-1;
        if(first<0 || i<first) {
            first=Math.max(0,count-page.capacity()/16);
            page.clear().limit((count-first)*16);
            channel.position((long)first*16);
            while(page.hasRemaining())if(channel.read(page)<0)throw new EOFException("History truncated");
            page.flip();
        }
        page.position((i-first)*16);
        var pos=BlockPos.of(page.getLong());
        var target=Block.stateById(page.getInt());
        var expected=Block.stateById(page.getInt());
        if(payload==null||!offsets.containsKey(i))return new Entry(pos,expected,target,null,null);
        long offset=offsets.get(i);
        var data=read(payload,offset+4,read(payload,offset,4).getInt());
        var tags=NbtIo.read(new DataInputStream(new ByteArrayInputStream(data.array())),NbtAccounter.create(8388608));
        return new Entry(pos,expected,target,tags.getCompound("after").orElse(null),tags.getCompound("before").orElse(null));
    }
    public void close() {
        try {if(payload!=null)payload.close();}catch(IOException ignored){}
        try {channel.close();}catch(IOException ignored){}
    }
}
