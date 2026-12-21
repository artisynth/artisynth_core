package maspack.fileutil;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import org.apache.commons.vfs2.FileSystemException;

import maspack.fileutil.FileTransferConnectionException.Reason;
import maspack.fileutil.uri.URIx;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests the classification of transfer failures by {@link
 * FileTransferConnectionException} and {@code FileManager.createException},
 * using synthetic exceptions (no network access).
 */
public class FileTransferConnectionExceptionTest extends UnitTest {

   static final URIx URI = new URIx ("https://repo.example.org/lib/x.jar");

   // VFS wraps the underlying exception in a FileSystemException
   FileSystemException vfs (Throwable cause) {
      return new FileSystemException ("vfs.provider.http/connect.error", cause);
   }

   FileSystemException httpStatus (String statusLine) {
      return new FileSystemException (
         "HEAD method failed for \"HttpResponseProxy{" + statusLine +
         " [Server: test]}\" with HTTP status {1}.");
   }

   void checkConnection (Throwable e, Reason reason, int status) {
      FileTransferException fe = FileManager.createException (null, e, URI);
      FileTransferConnectionException ce =
         FileTransferConnectionException.find (fe);
      if (ce == null) {
         throw new TestException (
            "no connection exception for " + e + ", message: " +
            fe.getMessage());
      }
      checkEquals ("reason", ce.getReason(), reason);
      checkEquals ("host", ce.getHost(), "repo.example.org");
      checkEquals ("status", ce.getHttpStatus(), status);
      // should be found when wrapped, e.g., by NativeLibraryManager
      RuntimeException wrapped = new RuntimeException ("wrapper", fe);
      if (FileTransferConnectionException.find (wrapped) != ce) {
         throw new TestException ("wrapped exception not found");
      }
   }

   void checkOther (Throwable e, String msgPart) {
      FileTransferException fe = FileManager.createException ("Prefix: ", e, URI);
      if (FileTransferConnectionException.find (fe) != null) {
         throw new TestException (
            "unexpected connection exception for " + e);
      }
      if (!fe.getMessage().startsWith ("Prefix: ") ||
          !fe.getMessage().contains (msgPart)) {
         throw new TestException (
            "message '" + fe.getMessage() + "' should start with 'Prefix: ' " +
            "and contain '" + msgPart + "'");
      }
   }

   public void test() {
      checkConnection (
         vfs (new UnknownHostException ("repo.example.org")),
         Reason.UNKNOWN_HOST, -1);
      checkConnection (
         vfs (new IOException ("wrapper", new ConnectException ("refused"))),
         Reason.CONNECT_FAILED, -1);
      checkConnection (
         vfs (new NoRouteToHostException ("no route")),
         Reason.CONNECT_FAILED, -1);
      checkConnection (
         vfs (new SocketTimeoutException ("Read timed out")),
         Reason.TIMED_OUT, -1);
      checkConnection (
         new IOException (new SocketException ("Connection reset")),
         Reason.CONNECTION_LOST, -1);
      checkConnection (
         httpStatus ("HTTP/1.1 503 Service Unavailable"),
         Reason.SERVER_ERROR, 503);
      checkConnection (
         httpStatus ("HTTP/1.0 500 Internal Server Error"),
         Reason.SERVER_ERROR, 500);

      // status code only, as reported for some responses
      checkConnection (
         new FileSystemException (
            "HEAD method failed for \"http://repo.example.org/x.jar\" " +
            "with HTTP status 503."),
         Reason.SERVER_ERROR, 503);

      checkOther (httpStatus ("HTTP/1.1 404 Not Found"), "HTTP 404 Not Found");
      checkOther (
         vfs (new FileNotFoundException ("<" + URI + ">")),
         "cannot find file <" + URI + ">");
      checkOther (
         vfs (new FileNotFoundException ("/lib/x.jar.part (Permission denied)")),
         "/lib/x.jar.part (Permission denied)");

      // a prefix is added to the message of a connection exception, too
      FileTransferException fe = FileManager.createException (
         "Prefix: ", vfs (new UnknownHostException ("x")), URI);
      checkEquals (
         "message", fe.getMessage(),
         "Prefix: cannot connect to server repo.example.org, " +
         "check your internet connection or the server address");

      // the system call name some JDKs append on Windows is removed
      fe = FileManager.createException (
         null, vfs (new ConnectException ("Connection refused: getsockopt")),
         URI);
      checkEquals (
         "message", fe.getMessage(),
         "Cannot connect to server repo.example.org: Connection refused");

      // existing FileTransferExceptions are returned unchanged
      FileTransferCancelledException cancelled =
         new FileTransferCancelledException ("cancelled");
      if (FileManager.createException (null, cancelled, URI) != cancelled) {
         throw new TestException ("cancel exception was replaced");
      }
   }

   public static void main (String[] args) {
      FileTransferConnectionExceptionTest tester =
         new FileTransferConnectionExceptionTest();
      tester.runtest();
   }
}
