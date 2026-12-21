package maspack.fileutil;

import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.vfs2.FileSystemException;

/**
 * Thrown when a file transfer fails because a server could not be reached
 * or did not respond properly, as opposed to failures such as a missing
 * remote file or an unwritable local folder. {@link #getReason} gives the
 * kind of failure. {@link Reason#UNKNOWN_HOST} usually means that the local
 * machine is offline, while {@link Reason#SERVER_ERROR} means that the server
 * was reached but is having problems. For the other reasons, either may
 * be the case.
 */
public class FileTransferConnectionException extends FileTransferException {

   private static final long serialVersionUID = 1L;

   /**
    * Describes why the server could not be used.
    */
   public enum Reason {
      /**
       * The server's host name could not be resolved
       */
      UNKNOWN_HOST,

      /**
       * The connection was refused or the host could not be reached
       */
      CONNECT_FAILED,

      /**
       * Connecting to the server, or waiting for it to respond, timed out
       */
      TIMED_OUT,

      /**
       * The connection was lost during the transfer
       */
      CONNECTION_LOST,

      /**
       * The server responded with an HTTP server error (status 5xx)
       */
      SERVER_ERROR
   };

   private Reason myReason;
   private String myHost;
   private int myHttpStatus = -1;

   public FileTransferConnectionException (
      String msg, Throwable cause, Reason reason, String host, int httpStatus) {
      super (msg, cause);
      myReason = reason;
      myHost = host;
      myHttpStatus = httpStatus;
   }

   /**
    * Returns the reason for the failure.
    *
    * @return failure reason
    */
   public Reason getReason() {
      return myReason;
   }

   /**
    * Returns the name of the server's host, if known.
    *
    * @return server host name, or {@code null}
    */
   public String getHost() {
      return myHost;
   }

   /**
    * Returns the HTTP status returned by the server, for {@link
    * Reason#SERVER_ERROR}.
    *
    * @return HTTP status, or -1 if there is none
    */
   public int getHttpStatus() {
      return myHttpStatus;
   }

   /**
    * Searches the cause chain of a throwable (starting with the throwable
    * itself) for a {@code FileTransferConnectionException}.
    *
    * @param t throwable to search
    * @return connection exception found, or {@code null}
    */
   public static FileTransferConnectionException find (Throwable t) {
      while (t != null) {
         if (t instanceof FileTransferConnectionException) {
            return (FileTransferConnectionException)t;
         }
         if (t.getCause() == t) {
            break;
         }
         t = t.getCause();
      }
      return null;
   }

   private static final Pattern myStatusPattern =
      Pattern.compile ("HTTP/[0-9.]+\\s+([0-9]{3})\\s*([A-Za-z][A-Za-z ]*)?");

   private static final Pattern myStatusCodePattern =
      Pattern.compile ("HTTP status ([0-9]{3})\\b");

   /**
    * Returns the HTTP status reported by a VFS exception in the cause chain
    * of {@code t}, as a two-element array giving the status code and reason
    * phrase, or {@code null} if none is found. VFS reports an HTTP failure
    * as a {@code FileSystemException} whose message contains either the
    * server's status line (e.g., "HTTP/1.1 503 Service Unavailable"), or
    * only the status code (e.g., "with HTTP status 503."), depending on the
    * response. In the latter case the reason phrase is empty.
    */
   static String[] findHttpStatus (Throwable t) {
      for ( ; t != null; t = (t.getCause() == t ? null : t.getCause())) {
         if (t instanceof FileSystemException && t.getMessage() != null) {
            Matcher m = myStatusPattern.matcher (t.getMessage());
            if (m.find()) {
               String phrase = (m.group(2) != null ? m.group(2).trim() : "");
               return new String[] { m.group(1), phrase };
            }
            m = myStatusCodePattern.matcher (t.getMessage());
            if (m.find()) {
               return new String[] { m.group(1), "" };
            }
         }
      }
      return null;
   }

   private static boolean isConnectTimeout (Throwable t) {
      // org.apache.http.conn.ConnectTimeoutException, checked by name to
      // avoid depending on the HTTP client classes
      return (t instanceof InterruptedIOException &&
              t.getClass().getName().endsWith (".ConnectTimeoutException"));
   }

   private static boolean isConnectionClosed (Throwable t) {
      // org.apache.http.ConnectionClosedException or TruncatedChunkException,
      // thrown when the server closes the connection before sending all the
      // data. Checked by name for the same reason as above.
      String name = t.getClass().getName();
      return (name.endsWith (".ConnectionClosedException") ||
              name.endsWith (".TruncatedChunkException"));
   }

   /**
    * Creates a connection exception describing {@code cause}, if it (or an
    * exception in its cause chain) indicates a connection or server
    * failure. Otherwise, returns {@code null}.
    *
    * @param cause exception to examine
    * @param host name of the server's host, if known
    * @return connection exception, or {@code null}
    */
   static FileTransferConnectionException create (Throwable cause, String host) {
      String server = (host != null ? "server " + host : "server");
      String[] status = findHttpStatus (cause);
      if (status != null) {
         int code = Integer.parseInt (status[0]);
         if (code >= 500 && code < 600) {
            String msg =
               server + " unavailable (HTTP " + code +
               (status[1].length() > 0 ? " " + status[1] : "") + ")";
            return new FileTransferConnectionException (
               capitalize(msg), cause, Reason.SERVER_ERROR, host, code);
         }
         return null;
      }
      for (Throwable t = cause; t != null;
           t = (t.getCause() == t ? null : t.getCause())) {
         Reason reason = null;
         String msg = null;
         if (t instanceof UnknownHostException) {
            reason = Reason.UNKNOWN_HOST;
            // keep the words "internet connection", which older code
            // looks for in the message
            msg = "Cannot connect to " + server +
               ", check your internet connection or the server address";
         }
         else if (isConnectTimeout (t)) {
            reason = Reason.TIMED_OUT;
            msg = "Timed out connecting to " + server;
         }
         else if (t instanceof SocketTimeoutException) {
            reason = Reason.TIMED_OUT;
            msg = "Timed out waiting for " + server + " to respond";
         }
         else if (t instanceof ConnectException ||
                  t instanceof NoRouteToHostException) {
            reason = Reason.CONNECT_FAILED;
            msg = "Cannot connect to " + server + ": " + rootMessage (t);
         }
         else if (t instanceof SocketException || isConnectionClosed (t)) {
            reason = Reason.CONNECTION_LOST;
            msg = "Connection to " + server + " lost: " + rootMessage (t);
         }
         if (reason != null) {
            return new FileTransferConnectionException (
               msg, cause, reason, host, -1);
         }
      }
      return null;
   }

   private static String rootMessage (Throwable t) {
      String msg = getRootThrowable(t).getMessage();
      if (msg != null) {
         // remove the name of the failed system call that some JDKs append
         // on Windows (e.g., "Connection refused: getsockopt")
         msg = msg.replaceFirst (": (getsockopt|connect)$", "");
      }
      return msg;
   }

   private static String capitalize (String str) {
      return Character.toUpperCase (str.charAt(0)) + str.substring (1);
   }
}
