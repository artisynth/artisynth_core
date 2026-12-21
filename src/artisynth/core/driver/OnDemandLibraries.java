/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.driver;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;

import javax.swing.SwingUtilities;

import artisynth.core.driver.LibraryInstaller.LibraryEntry;
import artisynth.core.util.ArtisynthPath;
import maspack.fileutil.DefaultConsoleFileTransferListener;
import maspack.fileutil.FileTransferCancelledException;
import maspack.fileutil.FileTransferConnectionException;
import maspack.fileutil.NativeLibraryManager;
import maspack.widgets.DownloadProgressDialog;

/**
 * Installs on-demand libraries: jar files that are marked {@code ondemand}
 * in the library list {@code lib/LIBRARIES}, and so are downloaded only when
 * code requests them, rather than when ArtiSynth is installed or updated.
 * They are usually large, system-specific jar files containing native
 * executables or libraries.
 *
 * <p>{@link #install} checks whether a library is present (and matches its
 * pinned hash, if any), and if not, downloads it. The download is done in a
 * separate thread, with progress shown in a {@link DownloadProgressDialog}
 * when a GUI component is supplied, or on the console otherwise. In both
 * cases {@code install} waits for the download to finish, and it may be
 * called from any thread: when called from the event dispatch thread, the
 * dialog is modal, so that the GUI remains responsive while the caller
 * waits.
 *
 * <p>The outcome is returned as a {@link Result}, whose {@link Status}
 * distinguishes the failures that a user can do something about (such as
 * being offline) from others, and whose message describes it.
 *
 * <p>This class is kept separate from {@link LibraryInstaller}, which is
 * packaged into a stand-alone jar file and so must not use GUI classes.
 */
public class OnDemandLibraries {

   /**
    * Outcome of an {@link #install} request.
    */
   public enum Status {
      /**
       * The library is present and valid (possibly after being downloaded).
       */
      AVAILABLE,

      /**
       * The library list has no on-demand entry with the requested name for
       * the current system.
       */
      NOT_SUPPORTED,

      /**
       * The library folder can't be written.
       */
      NOT_WRITABLE,

      /**
       * No server could be reached, so the computer is probably offline.
       */
      OFFLINE,

      /**
       * The library's server could not be used, but another server could
       * be reached, so the server is probably down.
       */
      SERVER_UNAVAILABLE,

      /**
       * The download was cancelled.
       */
      CANCELLED,

      /**
       * The download failed for another reason, such as a hash mismatch.
       */
      FAILED
   }

   /**
    * Describes the outcome of an {@link #install} request.
    */
   public static class Result {
      Status myStatus;
      File myFile;
      String myMessage;
      Exception myException;

      Result (Status status, File file, String message, Exception e) {
         myStatus = status;
         myFile = file;
         myMessage = message;
         myException = e;
      }

      /**
       * Returns the status of the request.
       */
      public Status getStatus() {
         return myStatus;
      }

      /**
       * Returns {@code true} if the library is available.
       */
      public boolean isAvailable() {
         return myStatus == Status.AVAILABLE;
      }

      /**
       * Returns the library's jar file, or {@code null} if the library list
       * has no entry for it.
       */
      public File getFile() {
         return myFile;
      }

      /**
       * Returns a message describing the outcome, suitable for showing to
       * the user, or {@code null} if the library is available.
       */
      public String getMessage() {
         return myMessage;
      }

      /**
       * Returns the exception that caused a failure, if any.
       */
      public Exception getException() {
         return myException;
      }

      public String toString() {
         return myStatus + (myMessage != null ? ": " + myMessage : "");
      }
   }

   /**
    * Default URLs used to check whether the computer is online when a
    * download fails, of which any whose host is the failed server's are
    * skipped.
    */
   public static final String[] DEFAULT_PROBE_URLS = new String[] {
      "https://www.artisynth.org/",
      "https://repo1.maven.org/maven2/"
   };

   /**
    * Timeout for each online check, in milliseconds.
    */
   public static final int PROBE_TIMEOUT_MSEC = 5000;

   private static OnDemandLibraries myDefault;

   private File myLibDir;
   private File myLibraryList;
   private String[] myProbeUrls = DEFAULT_PROBE_URLS;
   // jar files already found to be present and valid in this session
   private HashSet<File> myVerified = new HashSet<>();

   /**
    * Creates an instance that installs libraries into {@code libDir},
    * using the library list {@code libDir/LIBRARIES}.
    *
    * @param libDir library folder
    */
   public OnDemandLibraries (File libDir) {
      myLibDir = libDir.getAbsoluteFile();
      myLibraryList = new File (myLibDir, "LIBRARIES");
   }

   /**
    * Returns the default instance, which uses ArtiSynth's library folder.
    *
    * @return default instance
    */
   public static synchronized OnDemandLibraries getDefault() {
      if (myDefault == null) {
         myDefault = new OnDemandLibraries (
            ArtisynthPath.getHomeRelativeFile ("lib", "."));
      }
      return myDefault;
   }

   /**
    * Returns the library folder.
    *
    * @return library folder
    */
   public File getLibDir() {
      return myLibDir;
   }

   /**
    * Sets the URLs used to check whether the computer is online when a
    * download fails. Intended for testing.
    *
    * @param urls URLs to check
    */
   public void setProbeUrls (String... urls) {
      myProbeUrls = urls;
   }

   private LibraryInstaller createInstaller() throws IOException {
      LibraryInstaller installer = new LibraryInstaller();
      installer.setLibDir (myLibDir.toString());
      installer.readLibs (myLibraryList);
      return installer;
   }

   /**
    * Finds the on-demand entry, for the current system, whose name starts
    * with {@code prefix}.
    */
   private LibraryEntry findEntry (LibraryInstaller installer, String prefix) {
      List<LibraryEntry> entries = installer.getOnDemandEntries();
      for (LibraryEntry entry : entries) {
         if (entry.getName().startsWith (prefix)) {
            return entry;
         }
      }
      return null;
   }

   /**
    * Returns the jar file of the on-demand library whose name starts with
    * {@code prefix}, if it is present and valid, without downloading
    * anything.
    *
    * @param prefix start of the library's jar file name (e.g.,
    * "jave-nativebin-")
    * @return jar file, or {@code null} if it is not present and valid
    */
   public synchronized File getIfPresent (String prefix) {
      try {
         LibraryInstaller installer = createInstaller();
         LibraryEntry entry = findEntry (installer, prefix);
         if (entry != null && isPresent (installer, entry)) {
            return new File (myLibDir, entry.getName());
         }
      }
      catch (IOException e) {
         // treat as not present
      }
      return null;
   }

   private boolean isPresent (LibraryInstaller installer, LibraryEntry entry)
      throws IOException {
      File file = new File (myLibDir, entry.getName());
      if (myVerified.contains (file) && file.isFile()) {
         return true;
      }
      if (installer.jarIsPresent (entry.getName())) {
         myVerified.add (file);
         return true;
      }
      return false;
   }

   /**
    * Makes sure that the on-demand library whose jar file name starts with
    * {@code prefix} is present, downloading it if necessary. See the class
    * documentation for details.
    *
    * @param prefix start of the library's jar file name (e.g.,
    * "jave-nativebin-"); it should identify one on-demand entry for each
    * system
    * @param description short description of the library for messages
    * (e.g., "the H.264 encoder")
    * @param parent if not {@code null}, and a display is available, the
    * progress dialog is placed relative to this component's window;
    * otherwise, progress is printed on the console
    * @return the outcome
    */
   public synchronized Result install (
      String prefix, String description, Component parent) {

      LibraryInstaller installer;
      try {
         installer = createInstaller();
      }
      catch (IOException e) {
         return new Result (
            Status.FAILED, null,
            "Can't install " + description + ": " + e.getMessage(), e);
      }
      LibraryEntry entry = findEntry (installer, prefix);
      if (entry == null) {
         return new Result (
            Status.NOT_SUPPORTED, null,
            capitalize (description) + " is not available for this system ("+
            NativeLibraryManager.getSystemType() + ")", null);
      }
      File file = new File (myLibDir, entry.getName());
      try {
         if (isPresent (installer, entry)) {
            return new Result (Status.AVAILABLE, file, null, null);
         }
      }
      catch (IOException e) {
         // can't read the file; try to replace it
      }
      if (!myLibDir.isDirectory() || !Files.isWritable (myLibDir.toPath())) {
         return new Result (
            Status.NOT_WRITABLE, file,
            "Can't install " + description + ": the library folder " +
            myLibDir + " can't be written to", null);
      }
      Exception error = download (installer, entry, description, parent);
      if (error == null) {
         myVerified.add (file);
         System.out.println (
            "Installed " + myLibDir.getName() + "/" + entry.getName());
         return new Result (Status.AVAILABLE, file, null, null);
      }
      return classifyFailure (error, file, description);
   }

   /**
    * Downloads the library in a separate thread, waits for it to finish,
    * and returns the exception that caused it to fail, or {@code null} if
    * it succeeded.
    */
   private Exception download (
      LibraryInstaller installer, LibraryEntry entry,
      String description, Component parent) {

      final Exception[] error = new Exception[1];
      boolean useDialog =
         (parent != null && !GraphicsEnvironment.isHeadless());
      final DownloadProgressDialog[] dialog = new DownloadProgressDialog[1];

      Runnable task = new Runnable() {
         public void run() {
            try {
               installer.installJar (entry.getName(), dialog[0] != null ?
                  dialog[0] : new DefaultConsoleFileTransferListener());
            }
            catch (Exception e) {
               error[0] = e;
            }
            finally {
               if (dialog[0] != null) {
                  SwingUtilities.invokeLater (() -> dialog[0].dispose());
               }
            }
         }
      };
      Thread worker = new Thread (task, "OnDemandLibraries download");
      String title = "Downloading";
      String message = "Downloading " + description + " ...";

      if (useDialog && SwingUtilities.isEventDispatchThread()) {
         // A modal dialog runs a secondary event loop while it is visible,
         // so the GUI stays responsive. The worker disposes of the dialog
         // using invokeLater, which can't run before setVisible starts
         // that loop.
         dialog[0] = createDialog (parent, title, message, true, worker);
         worker.start();
         dialog[0].setVisible (true);
         joinWorker (worker);
      }
      else {
         if (useDialog) {
            try {
               SwingUtilities.invokeAndWait (() -> {
                  dialog[0] = createDialog (
                     parent, title, message, false, worker);
                  dialog[0].setVisible (true);
               });
            }
            catch (Exception e) {
               dialog[0] = null; // fall back to the console
            }
         }
         if (dialog[0] == null) {
            System.out.println (message);
         }
         worker.start();
         joinWorker (worker);
      }
      return error[0];
   }

   private DownloadProgressDialog createDialog (
      Component parent, String title, String message, boolean modal,
      Thread worker) {
      Window owner = (parent instanceof Window ?
         (Window)parent : SwingUtilities.getWindowAncestor (parent));
      DownloadProgressDialog dialog =
         new DownloadProgressDialog (owner, title, message, modal);
      // the download checks for interrupts between blocks
      dialog.setCancelAction (() -> worker.interrupt());
      return dialog;
   }

   /**
    * Waits for the worker to finish. If the waiting thread is interrupted,
    * the worker is interrupted too, cancelling the download, and the
    * waiting thread's interrupt status is restored afterwards.
    */
   private void joinWorker (Thread worker) {
      boolean interrupted = false;
      while (worker.isAlive()) {
         try {
            worker.join();
         }
         catch (InterruptedException e) {
            interrupted = true;
            worker.interrupt();
         }
      }
      if (interrupted) {
         Thread.currentThread().interrupt();
      }
   }

   /**
    * Creates the result for a failed download.
    */
   private Result classifyFailure (
      Exception e, File file, String description) {

      for (Throwable t = e; t != null; t = t.getCause()) {
         if (t instanceof FileTransferCancelledException) {
            return new Result (
               Status.CANCELLED, file,
               capitalize (description) +
               " is unavailable because the download was cancelled", e);
         }
         if (t.getCause() == t) {
            break;
         }
      }
      FileTransferConnectionException ce =
         FileTransferConnectionException.find (e);
      if (ce != null) {
         if (ce.getReason() ==
             FileTransferConnectionException.Reason.SERVER_ERROR) {
            // the message already says the server is unavailable
            return new Result (
               Status.SERVER_UNAVAILABLE, file,
               "Can't download " + description + ": " +
               uncapitalize (ce.getMessage()), e);
         }
         else if (isOnline (ce.getHost())) {
            String server = (ce.getHost() != null ?
               "the server " + ce.getHost() : "the server");
            return new Result (
               Status.SERVER_UNAVAILABLE, file,
               "Can't download " + description + ": " + server +
               " is not responding (" + ce.getMessage() + ")", e);
         }
         else {
            return new Result (
               Status.OFFLINE, file,
               "Can't download " + description +
               ": this computer appears to be offline (" +
               ce.getMessage() + ")", e);
         }
      }
      return new Result (
         Status.FAILED, file,
         "Can't download " + description + ": " +
         LibraryInstaller.messageOf (e), e);
   }

   /**
    * Returns {@code true} if any of the probe URLs, other than those on
    * {@code failedHost}, responds.
    */
   boolean isOnline (String failedHost) {
      for (String urlStr : myProbeUrls) {
         try {
            URL url = new URL (urlStr);
            if (failedHost != null &&
                failedHost.equalsIgnoreCase (url.getHost())) {
               continue;
            }
            HttpURLConnection conn = (HttpURLConnection)url.openConnection();
            conn.setConnectTimeout (PROBE_TIMEOUT_MSEC);
            conn.setReadTimeout (PROBE_TIMEOUT_MSEC);
            conn.setRequestMethod ("HEAD");
            try {
               conn.getResponseCode(); // any response means we're online
               return true;
            }
            finally {
               conn.disconnect();
            }
         }
         catch (IOException e) {
            // try the next one
         }
      }
      return false;
   }

   private static String uncapitalize (String str) {
      if (str == null || str.length() < 2 ||
          Character.isUpperCase (str.charAt(1))) {
         return str; // leave acronyms alone
      }
      return Character.toLowerCase (str.charAt(0)) + str.substring (1);
   }

   private static String capitalize (String str) {
      if (str == null || str.length() == 0) {
         return str;
      }
      return Character.toUpperCase (str.charAt(0)) + str.substring (1);
   }
}
