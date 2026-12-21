/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.driver;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import artisynth.core.driver.OnDemandLibraries.Result;
import artisynth.core.driver.OnDemandLibraries.Status;
import maspack.crypt.Hasher;
import maspack.fileutil.NativeLibraryManager;
import maspack.fileutil.NativeLibraryManager.SystemType;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests {@link OnDemandLibraries} in console mode, using a local HTTP server
 * (no network access is needed).
 */
public class OnDemandLibrariesTest extends UnitTest {

   File myTmpDir;
   File myLibDir;
   HttpServer myServer;
   String myBase;           // base URL of the local server
   byte[] myData;           // content of the served jar file
   String myHash;           // its SHA-256 hash
   String myZeroHash;

   static final String DESC = "the test library";

   void handle (HttpExchange ex, int status, byte[] data, long sleepMsec)
      throws IOException {
      boolean head = ex.getRequestMethod().equals ("HEAD");
      if (data == null || head) {
         ex.getResponseHeaders().add (
            "Content-Length", data == null ? "0" : ""+data.length);
         ex.sendResponseHeaders (status, -1);
      }
      else {
         ex.sendResponseHeaders (status, data.length);
         try (OutputStream out = ex.getResponseBody()) {
            for (int off=0; off<data.length; off+=8192) {
               out.write (data, off, Math.min (8192, data.length-off));
               if (sleepMsec > 0) {
                  Thread.sleep (sleepMsec);
               }
            }
         }
         catch (Exception e) {
            // client went away
         }
      }
      ex.close();
   }

   void startServer() throws IOException {
      myServer = HttpServer.create (new InetSocketAddress ("127.0.0.1", 0), 0);
      // the HTTP client checks the server root first
      myServer.createContext ("/", ex -> handle (ex, 200, null, 0));
      myServer.createContext ("/lib.jar", ex -> handle (ex, 200, myData, 0));
      myServer.createContext ("/slow.jar", ex -> handle (ex, 200, myData, 20));
      myServer.createContext ("/down.jar", ex -> handle (ex, 503, null, 0));
      myServer.setExecutor (java.util.concurrent.Executors.newCachedThreadPool());
      myServer.start();
      myBase = "http://127.0.0.1:" + myServer.getAddress().getPort();
   }

   OnDemandLibraries create (String... lines) throws IOException {
      Files.write (new File (myLibDir, "LIBRARIES").toPath(),
                   Arrays.asList (lines));
      OnDemandLibraries odl = new OnDemandLibraries (myLibDir);
      // "localhost", since a probe on the failed host (127.0.0.1) is skipped
      odl.setProbeUrls (
         "http://localhost:" + myServer.getAddress().getPort() + "/");
      return odl;
   }

   String entry (String name, String path, String hash) {
      return "Linux64 " + name + " ondemand url=" + myBase + path +
         " sha256=" + hash;
   }

   void checkStatus (String what, Result r, Status status) {
      if (r.getStatus() != status) {
         throw new TestException (
            what + ": status " + r + ", expected " + status);
      }
      if ((status == Status.AVAILABLE) != (r.getMessage() == null)) {
         throw new TestException (what + ": unexpected message " + r);
      }
   }

   void checkFiles (String what, String... names) {
      String[] list = myLibDir.list();
      Arrays.sort (list);
      String[] expected = names.clone();
      Arrays.sort (expected);
      if (!Arrays.equals (list, expected)) {
         throw new TestException (
            what + ": files " + Arrays.toString (list) + ", expected " +
            Arrays.toString (expected));
      }
   }

   void clearLibDir() {
      for (File f : myLibDir.listFiles()) {
         f.delete();
      }
   }

   void testInstall() throws IOException {
      clearLibDir();
      OnDemandLibraries odl = create (
         entry ("foo-1.0.jar", "/lib.jar", myHash),
         entry ("bad-1.0.jar", "/lib.jar", myZeroHash),
         "Windows64 win-1.0.jar ondemand url=" + myBase + "/lib.jar sha256=" +
         myHash);

      checkStatus ("not listed", odl.install ("none-", DESC, null),
                   Status.NOT_SUPPORTED);
      checkStatus ("other system", odl.install ("win-", DESC, null),
                   Status.NOT_SUPPORTED);
      if (odl.getIfPresent ("foo-") != null) {
         throw new TestException ("getIfPresent found missing file");
      }
      Result r = odl.install ("foo-", DESC, null);
      checkStatus ("install", r, Status.AVAILABLE);
      if (!Hasher.sha256 (r.getFile()).equalsIgnoreCase (myHash)) {
         throw new TestException ("installed file has wrong hash");
      }
      checkFiles ("install", "LIBRARIES", "foo-1.0.jar");
      if (odl.getIfPresent ("foo-") == null) {
         throw new TestException ("getIfPresent didn't find installed file");
      }
      checkStatus ("present", odl.install ("foo-", DESC, null),
                   Status.AVAILABLE);

      // a corrupted file is replaced, by an instance without the session
      // cache of verified files
      Files.write (r.getFile().toPath(), "junk".getBytes());
      odl = create (entry ("foo-1.0.jar", "/lib.jar", myHash));
      r = odl.install ("foo-", DESC, null);
      checkStatus ("replace", r, Status.AVAILABLE);
      if (!Hasher.sha256 (r.getFile()).equalsIgnoreCase (myHash)) {
         throw new TestException ("replaced file has wrong hash");
      }

      odl = create (entry ("bad-1.0.jar", "/lib.jar", myZeroHash));
      checkStatus ("hash mismatch", odl.install ("bad-", DESC, null),
                   Status.FAILED);
      checkFiles ("hash mismatch", "LIBRARIES", "foo-1.0.jar");
   }

   void testFailures() throws IOException {
      clearLibDir();
      OnDemandLibraries odl = create (
         entry ("down-1.0.jar", "/down.jar", myHash),
         "Linux64 refused-1.0.jar ondemand url=http://127.0.0.1:1/x.jar " +
         "sha256=" + myHash);
      checkStatus ("503", odl.install ("down-", DESC, null),
                   Status.SERVER_UNAVAILABLE);
      // refused, but the probe server is up
      checkStatus ("refused, online", odl.install ("refused-", DESC, null),
                   Status.SERVER_UNAVAILABLE);
      // refused, and the probe fails too
      odl.setProbeUrls ("http://localhost:1/");
      checkStatus ("refused, offline", odl.install ("refused-", DESC, null),
                   Status.OFFLINE);
      checkFiles ("failures", "LIBRARIES");

      // library folder not writable
      if (myLibDir.setWritable (false)) {
         try {
            if (!Files.isWritable (myLibDir.toPath())) { // false if root
               odl = new OnDemandLibraries (myLibDir);
               checkStatus ("not writable", odl.install ("down-", DESC, null),
                            Status.NOT_WRITABLE);
            }
         }
         finally {
            myLibDir.setWritable (true);
         }
      }
   }

   void testCancel() throws IOException {
      clearLibDir();
      OnDemandLibraries odl = create (entry ("slow-1.0.jar", "/slow.jar", myHash));
      Thread caller = Thread.currentThread();
      Thread interrupter = new Thread (() -> {
         try {
            Thread.sleep (500);
         }
         catch (InterruptedException e) {
         }
         caller.interrupt();
      });
      interrupter.start();
      Result r = odl.install ("slow-", DESC, null);
      boolean interrupted = Thread.interrupted(); // also clears the status
      checkStatus ("cancel", r, Status.CANCELLED);
      if (!interrupted) {
         throw new TestException ("caller's interrupt status not restored");
      }
      checkFiles ("cancel", "LIBRARIES");
   }

   public void test() throws IOException {
      SystemType savedType = NativeLibraryManager.getSystemType();
      myTmpDir = Files.createTempDirectory ("ondemandtest").toFile();
      myLibDir = new File (myTmpDir, "lib");
      myLibDir.mkdirs();
      // random content, about 2 MB, so the slow download takes a few seconds
      myData = new byte[2000000];
      new Random(1234).nextBytes (myData);
      File tmp = new File (myTmpDir, "data");
      Files.write (tmp.toPath(), myData);
      myHash = Hasher.sha256 (tmp);
      tmp.delete();
      char[] zeros = new char[64];
      Arrays.fill (zeros, '0');
      myZeroHash = new String (zeros);
      startServer();
      try {
         NativeLibraryManager.setSystemType (SystemType.Linux64);
         testInstall();
         testFailures();
         testCancel();
      }
      finally {
         myServer.stop (0);
         NativeLibraryManager.setSystemType (savedType);
         clearLibDir();
         myLibDir.delete();
         myTmpDir.delete();
      }
   }

   public static void main (String[] args) {
      OnDemandLibrariesTest tester = new OnDemandLibrariesTest();
      tester.runtest();
   }
}
