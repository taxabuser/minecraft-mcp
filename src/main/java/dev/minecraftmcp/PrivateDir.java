package dev.minecraftmcp;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class PrivateDir {
    static Path open(Path dir)throws IOException{
        if(dir.getFileSystem().supportedFileAttributeViews().contains("posix")){
            var perms=PosixFilePermissions.fromString("rwx------");
            if(!Files.exists(dir,LinkOption.NOFOLLOW_LINKS))Files.createDirectory(dir,PosixFilePermissions.asFileAttribute(perms));
            if(!real(dir)||!Files.getPosixFilePermissions(dir).equals(perms)
                    ||!Files.getOwner(dir).getName().equals(System.getProperty("user.name")))
                throw new IOException("Expected private directory owned by current user: "+dir.toAbsolutePath());
            return dir;
        }
        // Windows. Game folders outside the profile are often readable by everyone, so replace the inherited list.
        if(!Files.exists(dir,LinkOption.NOFOLLOW_LINKS))Files.createDirectory(dir);
        if(!real(dir))throw new IOException("Expected a plain directory: "+dir.toAbsolutePath());
        var acl=Files.getFileAttributeView(dir,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(acl==null)throw new IOException("The file system cannot protect "+dir.toAbsolutePath());
        var name=ProcessHandle.current().info().user().orElse(System.getProperty("user.name"));
        var me=dir.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(name);
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(me)
            .setPermissions(EnumSet.allOf(AclEntryPermission.class))
            .setFlags(AclEntryFlag.FILE_INHERIT,AclEntryFlag.DIRECTORY_INHERIT).build()));
        for(var entry:acl.getAcl())if(!entry.principal().equals(me))
            throw new IOException("Others can access "+dir.toAbsolutePath()+": "+entry.principal().getName());
        return dir;
    }
    private static boolean real(Path dir)throws IOException{
        var type=Files.readAttributes(dir,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        return type.isDirectory()&&!type.isSymbolicLink()&&!type.isOther();
    }

    static Path address(Path socket){
        var absolute=socket.toAbsolutePath();
        return absolute.toString().getBytes(UTF_8).length<=100?absolute:socket;
    }

    static Path announce(Path home,Path game)throws IOException{
        var games=open(open(home).resolve("games"));
        var folder=game.toAbsolutePath().normalize().toString();
        var file=games.resolve(UUID.nameUUIDFromBytes(folder.getBytes(UTF_8)).toString().substring(0,8));
        var next=Files.createTempFile(home,"game-",".tmp");
        try{
            Files.writeString(next,folder);
            Files.move(next,file,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(next);}
        return file;
    }
}
