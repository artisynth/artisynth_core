/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.driver;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import artisynth.core.driver.LibraryInstaller.LibraryEntry;
import maspack.fileutil.NativeLibraryManager;
import maspack.fileutil.NativeLibraryManager.SystemType;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests the parsing of library lists by LibraryInstaller, including entry
 * attributes. Requires no network access.
 */
public class LibraryInstallerTest extends UnitTest {

   static final String HASH =
      "3a0446dcfe9f5df3aa1a09eaf7b095a58d28d5d22b7ee71a61840b706bf75c2e";

   File myTmpDir;

   LibraryInstaller createInstaller () {
      LibraryInstaller installer = new LibraryInstaller();
      installer.setLibDir (myTmpDir.toString());
      // bogus source, so that any download attempt fails
      installer.setRemoteSource ("https://invalid.example/lib/");
      return installer;
   }

   LibraryInstaller readList (String... lines) throws IOException {
      File file = new File (myTmpDir, "LIBRARIES");
      Files.write (file.toPath(), Arrays.asList (lines),
                   StandardCharsets.UTF_8);
      LibraryInstaller installer = createInstaller();
      installer.readLibs (file);
      return installer;
   }

   void checkError (String expected, String... lines) {
      try {
         readList (lines);
      }
      catch (IOException e) {
         if (!e.getMessage().contains (expected)) {
            throw new TestException (
               "Expected error containing '"+expected+"', got '"+
               e.getMessage()+"'");
         }
         return;
      }
      throw new TestException (
         "Expected error containing '"+expected+"' for "+
         Arrays.toString(lines));
   }

   void testJarNames () {
      checkEquals ("stem", LibraryInstaller.getJarStem (
                      "jogl-all-2.6.0.jar"), "jogl-all");
      checkEquals ("stem", LibraryInstaller.getJarStem (
                      "jogl-all-2.6.0-natives-macosx-universal.jar"),
                   "jogl-all-natives-macosx-universal");
      checkEquals ("stem", LibraryInstaller.getJarStem (
                      "jython.jar"), "jython");
      checkEquals ("stem", LibraryInstaller.getJarStem (
                      "gpcj-2.2.0-full.jar"), "gpcj-full");
      checkEquals ("coords", Arrays.asList (
                      LibraryInstaller.getMavenCoordinates (
                         "jogl-all-2.6.0-natives-linux-amd64.jar")),
                   Arrays.asList ("jogl-all", "2.6.0", "natives-linux-amd64"));
      checkEquals ("coords", Arrays.asList (
                      LibraryInstaller.getMavenCoordinates (
                         "jave-nativebin-linux64-4.2.0.jar")),
                   Arrays.asList ("jave-nativebin-linux64", "4.2.0", null));
      check ("coords", LibraryInstaller.getMavenCoordinates (
                "jython.jar") == null);
      checkEquals ("maven url", LibraryInstaller.getMavenUrl (
                      "ws.schild", "jave-nativebin-linux64-4.2.0.jar"),
                   "https://repo1.maven.org/maven2/ws/schild/"+
                   "jave-nativebin-linux64/4.2.0/"+
                   "jave-nativebin-linux64-4.2.0.jar");
   }

   void testParsing () throws IOException {
      LibraryInstaller installer = readList (
         "# comment",
         "",
         "argparser.jar   # trailing comment",
         "gson-2.13.2.jar maven=com.google.code.gson sha256="+HASH,
         "Linux64 jave-nativebin-linux64-4.2.0.jar ondemand maven=ws.schild "+
         "sha256="+HASH.toUpperCase(),
         "Windows64 jave-nativebin-win64-4.2.0.jar ondemand maven=ws.schild "+
         "sha256="+HASH,
         "Linux64 foo-1.0.jar sha256="+HASH+" url=https://example.com/foo.jar",
         "libiomp5.so.2026.1 link=libiomp5.so");

      checkEquals ("jars", installer.getJarnames(), Arrays.asList (
                      "argparser.jar", "gson-2.13.2.jar",
                      "jave-nativebin-linux64-4.2.0.jar", "foo-1.0.jar"));
      checkEquals ("classpath jars", installer.myClasspathJarnames,
                   Arrays.asList ("argparser.jar", "gson-2.13.2.jar"));

      LibraryEntry entry = installer.getEntry ("argparser.jar");
      check ("plain entry", entry != null && !entry.isOnDemand() &&
             entry.getMavenGroup() == null && entry.getSha256() == null);
      checkEquals ("plain source", installer.getSourceUrl ("argparser.jar"),
                   "https://invalid.example/lib/argparser.jar");

      entry = installer.getEntry ("jave-nativebin-linux64-4.2.0.jar");
      check ("ondemand", entry.isOnDemand());
      checkEquals ("sysType", entry.getSystemType(), SystemType.Linux64);
      checkEquals ("group", entry.getMavenGroup(), "ws.schild");
      checkEquals ("sha256 lower case", entry.getSha256(), HASH);
      checkEquals ("maven source", installer.getSourceUrl (entry.getName()),
                   LibraryInstaller.getMavenUrl ("ws.schild", entry.getName()));

      check ("other system", installer.getEntry (
                "jave-nativebin-win64-4.2.0.jar") == null);
      checkEquals ("url source", installer.getSourceUrl ("foo-1.0.jar"),
                   "https://example.com/foo.jar");
      checkEquals ("link", installer.getEntry (
                      "libiomp5.so.2026.1").getLinkName(), "libiomp5.so");
   }

   void testErrors () {
      checkError ("requires a system specifier",
                  "foo-1.0.jar ondemand");
      checkError ("only supported for jar files",
                  "Linux64 libfoo.so.1 ondemand");
      checkError ("only supported for jar files",
                  "libfoo.so.1 sha256="+HASH);
      checkError ("requires a 'sha256' attribute",
                  "foo-1.0.jar maven=org.foo");
      checkError ("requires a 'sha256' attribute",
                  "foo-1.0.jar url=https://example.com/foo.jar");
      checkError ("can't both be given",
                  "foo-1.0.jar maven=org.foo url=https://example.com/f.jar "+
                  "sha256="+HASH);
      checkError ("has no version",
                  "foo.jar maven=org.foo sha256="+HASH);
      checkError ("Invalid SHA-256",
                  "foo-1.0.jar sha256=1234");
      checkError ("Invalid URL",
                  "foo-1.0.jar url=foo.jar sha256="+HASH);
      checkError ("Invalid Maven group",
                  "foo-1.0.jar maven=org/foo sha256="+HASH);
      checkError ("Repeated attribute 'ondemand'",
                  "Linux64 foo-1.0.jar ondemand ondemand");
      checkError ("Repeated attribute 'sha256'",
                  "foo-1.0.jar sha256="+HASH+" sha256="+HASH);
      checkError ("Unknown attribute 'foo'",
                  "foo-1.0.jar foo=bar");
      checkError ("takes no value",
                  "Linux64 foo-1.0.jar ondemand=true");
      checkError ("Missing value",
                  "foo-1.0.jar sha256=");
      checkError ("must follow a library name",
                  "ondemand foo-1.0.jar");
      checkError ("Unexpected token 'bar.jar'",
                  "Linux64 foo-1.0.jar ondemand bar.jar");
      checkError ("Unexpected token 'baz'",
                  "Linux64 foo-1.0.jar baz");
      checkError ("Illegal system specifier",
                  "Foonix foo-1.0.jar");
      checkError ("Link not allowed",
                  "foo-1.0.jar link=foo.jar");
      checkError ("Wildcard not allowed",
                  "foo-*.jar");
      checkError ("line 3", "argparser.jar", "", "foo-1.0.jar foo=bar");
   }

   void testObsolete () throws IOException {
      File file = new File (myTmpDir, "OBSOLETE");
      Files.write (file.toPath(), Arrays.asList (
                      "old-*.jar", "Linux64 foo-1.0.jar ondemand"),
                   StandardCharsets.UTF_8);
      LibraryInstaller installer = createInstaller();
      try {
         installer.readObsolete (file);
         throw new TestException ("attribute in obsolete list not detected");
      }
      catch (IOException e) {
         check ("obsolete error", e.getMessage().contains (
                   "Attributes not allowed for obsolete library"));
      }
   }

   void testOnDemandNotInstalled () throws IOException {
      LibraryInstaller installer = readList (
         "Linux64 jave-nativebin-linux64-4.2.0.jar ondemand maven=ws.schild "+
         "sha256="+HASH);
      // the source is bogus, so this returns -1 if a download is attempted
      int numDownloads;
      try {
         numDownloads = installer.verifyJars (false);
      }
      catch (Exception e) {
         throw new IOException (e);
      }
      checkEquals ("downloads", numDownloads, 0);
      check ("not installed", !new File (
                myTmpDir, "jave-nativebin-linux64-4.2.0.jar").exists());
   }

   public void test() throws IOException {
      SystemType savedType = NativeLibraryManager.getSystemType();
      myTmpDir = Files.createTempDirectory ("libinstalltest").toFile();
      try {
         NativeLibraryManager.setSystemType (SystemType.Linux64);
         testJarNames();
         testParsing();
         testErrors();
         testObsolete();
         testOnDemandNotInstalled();
      }
      finally {
         NativeLibraryManager.setSystemType (savedType);
         File[] files = myTmpDir.listFiles();
         if (files != null) {
            for (File f : files) {
               f.delete();
            }
         }
         myTmpDir.delete();
      }
   }

   public static void main (String[] args) {
      LibraryInstallerTest tester = new LibraryInstallerTest();
      tester.runtest();
   }
}
