package dev.minecraftmcp;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.storage.TagValueInput;
import net.neoforged.neoforge.common.CommonHooks;
import static dev.minecraftmcp.MinecraftMcp.*;

final class BlockData {
    static CompoundTag snapshot(ServerLevel level,BlockPos pos) {
        var be=level.getBlockEntity(pos);
        check(be!=null,"Missing block entity at "+pos);
        var tag=be.saveWithFullMetadata(level.registryAccess());
        tag.remove("x");tag.remove("y");tag.remove("z");
        // Storage Drawers sets this on every load and clears it a tick later.
        if(tag.getStringOr("id","").startsWith("storagedrawers:"))tag.remove("Validate");
        check(tag.sizeInBytes()<=2097152,"Block entity larger than 2 MiB");
        return tag;
    }
    static void validate(BlockState state,CompoundTag data) {
        var type=BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(Identifier.parse(data.getStringOr("id","")))
            .orElseThrow(()->new IllegalArgumentException("Unregistered block entity type"));
        check(state.hasBlockEntity()&&type.isValid(state),"Incompatible block entity for "+state);
    }

    static void place(ServerLevel level,BlockPos pos,BlockState state,CompoundTag data,Volume.Shape shape) {
        if(data!=null)validate(state,data);
        var old=level.getBlockState(pos);
        if(old.hasBlockEntity()) {
            check(level.setBlock(pos,Blocks.BARRIER.defaultBlockState(),Block.UPDATE_SKIP_ALL_SIDEEFFECTS|Block.UPDATE_INVISIBLE),"Cannot detach old block entity");
        }
        if(level.getBlockState(pos)!=state)
            check(level.setBlock(pos,state,Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE|Block.UPDATE_SUPPRESS_DROPS),"Could not place block");
        if(data!=null) {
            var be=level.getBlockEntity(pos);
            check(be!=null && data.getStringOr("id","").equals(String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType()))),"Destination type mismatch");
            var payload=data.copy();
            payload.putInt("x",pos.getX());payload.putInt("y",pos.getY());payload.putInt("z",pos.getZ());
            var errors=new ProblemReporter.Collector();
            be.loadWithComponents(TagValueInput.create(errors,level.registryAccess(),payload));
            if(!errors.isEmpty())throw new IllegalArgumentException("Block entity data rejected: "+errors.getReport().substring(0,Math.min(400,errors.getReport().length())));
            if(shape!=null) CommonHooks.applyStructureRotation(be,payload,new StructurePlaceSettings().setMirror(shape.mirror).setRotation(shape.turn));
            be.setChanged();
        }
        level.sendBlockUpdated(pos,old,state,Block.UPDATE_ALL);
        level.updateNeighborsAt(pos,state.getBlock());
        level.updateNeighbourForOutputSignal(pos,state.getBlock());
    }
}
