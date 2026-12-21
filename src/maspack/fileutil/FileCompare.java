package maspack.fileutil;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class FileCompare {
   
   public boolean fileContentsEqual (File file0, File file1) throws IOException {
      if (!file0.canRead()) {
         throw new IOException ("Can't read file " + file0);
      }
      if (!file1.canRead()) {
         throw new IOException ("Can't read file " + file1);
      }
      Path path0 = file0.toPath();
      Path path1 = file1.toPath();
      final long size = Files.size(path0);
      if (size != Files.size(path1)) {
         return false;
      }
      if (size < 5000000) {
        return Arrays.equals (
           Files.readAllBytes(path0), Files.readAllBytes(path1));
      }
      BufferedInputStream is0 = null;
      BufferedInputStream is1 = null;
      try {
         is0 = new BufferedInputStream (Files.newInputStream(path0));
         is1 = new BufferedInputStream (Files.newInputStream(path1));
         int data;
         while ((data = is0.read()) != -1) {
            if (data != is1.read()) {
               return false;
            }
         }
      }
      catch (Exception e) {
         throw new IOException ("Error reading files", e);
      }
      finally {
         if (is0 != null) {
            is0.close();
         }
         if (is1 != null) {
            is1.close();
         }
      }
      return true;
   }

   public static void main (String[] args) throws IOException {
      if (args.length != 2) {
         System.out.println ("Usage: FileCompare <file0> <file1>");
      }
      FileCompare comp = new FileCompare();
      if (comp.fileContentsEqual (new File(args[0]), new File(args[1]))) {
         System.out.println ("EQUAL");
      }
      else {
         System.out.println ("NOT EQUAL");
      }
   }
}
