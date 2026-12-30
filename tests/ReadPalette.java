// SPDX-License-Identifier: Apache-2.0
import org.eclipse.lemminx.customservice.synapse.connectors.ConnectorReader;
import java.io.*;
import java.util.*;
import java.nio.file.*;
import java.util.zip.*;
public class ReadPalette {
 public static void main(String[] args) throws Exception {
   File archive=new File(args[0]).getCanonicalFile();
   Path project=Files.createTempDirectory(Paths.get(".").toAbsolutePath().normalize(),"palette-");
   Path root=project.resolve(archive.getName().replace(".zip",""));
   try(ZipFile zip=new ZipFile(archive)) {
     for(ZipEntry entry: Collections.list(zip.entries())){
       Path target=root.resolve(entry.getName()).normalize();
       if(!target.startsWith(root))throw new IOException();
       if(!entry.isDirectory()) {Files.createDirectories(target.getParent());try(InputStream in=zip.getInputStream(entry)){Files.copy(in,target);}}
     }
   }
   var reader=new ConnectorReader();
   String name;
   try(ZipFile zip=new ZipFile(archive)){name=reader.getConnectorName(zip);}
   if(!"genericha".equals(name)||!name.equals(reader.getConnectorName(root.toFile())))throw new AssertionError("Invalid connector ID "+name);
   System.out.println("ZIP name: "+name);
   var c=reader.readConnector(root.toString(),project.toString());
   System.out.println(c.getName()+" / "+c.getDisplayName()+" / "+c.getIconPath());
   if(!"genericha".equals(c.getName())||c.getActions().size()!=6)throw new AssertionError();
   for(var a:c.getActions()) {
     System.out.println(a.getName()+" | "+a.getDisplayName()+" | "+a.getTag()+" | "+a.getParameters().size()+" | "+a.getUiSchemaPath());
     if(Boolean.TRUE.equals(a.getHidden())||a.getUiSchemaPath()==null||a.getParameters().isEmpty())throw new AssertionError(a.getName());
   }
   System.out.println("PASS: VS Code MI connector parser read all 6 operations.");
   System.exit(0);
 }
}
