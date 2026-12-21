/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.driver;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import maspack.crypt.Hasher;
import maspack.fileutil.DefaultConsoleFileTransferListener;
import maspack.fileutil.FileManager;
import maspack.fileutil.FileTransferCancelledException;
import maspack.fileutil.FileTransferConnectionException;
import maspack.fileutil.FileTransferListener;
import maspack.fileutil.NativeLibraryManager;
import maspack.fileutil.NativeLibraryManager.SystemType;
import maspack.fileutil.uri.URIx;
import maspack.fileutil.uri.URIxSyntaxException;
import maspack.util.Logger.LogLevel;
 
/**
 * Class to installer Artisynth libraries (both jar files and native binaries).
 * It is intended to be callable as both as a standalone application and from
 * within ArtiSynth. By default, it finds the libraries to load in the file
 * lib/LIBRARIES, where lib/ is the folder next to the one containing this
 * class (i.e., next to bin/ when run from bin/libraryInstaller.jar, or next to
 * classes/ when run from ArtiSynth's compiled classes).
 *
 * <p>Libraries that are no longer needed can be listed in the file
 * lib/OBSOLETE, so that they are removed along with older versions of the
 * current libraries (see {@link #removeOldJars} and {@link
 * #removeOldNativeLibs}).
 *
 * <p>Entries in the library list can carry attributes (see {@link
 * LibraryEntry}), which can mark a jar file as <i>on demand</i> (installed
 * only when code asks for it), give it a source other than the ArtiSynth
 * file server (such as Maven Central), and pin its SHA-256 hash.
 *
 * <p>Dependencies: this class is packaged, together with its nested
 * classes, into bin/libraryInstaller.jar by bin/buildLibraryInstallerJar, so
 * that libraries can be installed before ArtiSynth is compiled. It must
 * therefore depend only on the classes that script includes (mainly
 * maspack.fileutil, maspack.crypt and a few maspack.util classes), plus
 * vfs2.jar. In particular, it should not use GUI code such as
 * maspack.widgets: progress reporting should be done through a {@link
 * FileTransferListener} supplied by the caller. Any code that needs other
 * classes should be placed in a separate top-level class.
 */
public class LibraryInstaller {

   /**
    * Default Maven repository used for entries with a {@code maven}
    * attribute.
    */
   public static final String DEFAULT_MAVEN_REPOSITORY =
      "https://repo1.maven.org/maven2/";

   private static String myRemoteSource = null;
   private static String myMavenRepository = DEFAULT_MAVEN_REPOSITORY;

   /**
    * Describes an entry in the library list, together with its optional
    * attributes. Attributes follow the library name and have the form
    * {@code key=value}, except for {@code ondemand}, which is a bare
    * keyword:
    *
    * <dl>
    * <dt>{@code link=<name>}</dt>
    * <dd>native libraries only: makes the library available under the
    * system-specific file name {@code <name>}.</dd>
    * <dt>{@code ondemand}</dt>
    * <dd>jar files with a system specifier only: the file is not installed
    * when libraries are verified, but only when code requests it. If it is
    * present, it is updated and its older versions removed like those of any
    * other entry.</dd>
    * <dt>{@code maven=<groupId>}</dt>
    * <dd>jar files only: the file is obtained from a Maven repository (Maven
    * Central by default), with the artifact id, version and classifier
    * taken from the file name, which must have the Maven form
    * {@code <artifactId>-<version>[-<classifier>].jar}.</dd>
    * <dt>{@code url=<url>}</dt>
    * <dd>jar files only: the file is obtained from {@code <url>}.</dd>
    * <dt>{@code sha256=<hash>}</dt>
    * <dd>jar files only: the file's SHA-256 hash, as 64 hex digits. A
    * downloaded file is checked against it, and an existing file is updated
    * if it does not match. Required with {@code maven} or {@code url}.</dd>
    * </dl>
    */
   public static class LibraryEntry {
      String myName;
      SystemType mySysType;
      String myLinkName;
      boolean myOnDemand;
      String myMavenGroup;
      String myUrl;
      String mySha256;

      LibraryEntry (String name) {
         myName = name;
      }

      /**
       * Returns the library name.
       */
      public String getName() {
         return myName;
      }

      /**
       * Returns the system specifier, or {@code null} if there is none.
       */
      public SystemType getSystemType() {
         return mySysType;
      }

      /**
       * Returns the link name, or {@code null} if there is none.
       */
      public String getLinkName() {
         return myLinkName;
      }

      /**
       * Returns {@code true} if the library is installed on demand.
       */
      public boolean isOnDemand() {
         return myOnDemand;
      }

      /**
       * Returns the Maven group id, or {@code null} if there is none.
       */
      public String getMavenGroup() {
         return myMavenGroup;
      }

      /**
       * Returns the explicit source URL, or {@code null} if there is none.
       */
      public String getUrl() {
         return myUrl;
      }

      /**
       * Returns the pinned SHA-256 hash, in lower case hex, or {@code null}
       * if there is none.
       */
      public String getSha256() {
         return mySha256;
      }
   }

   private static String SEP = File.separator;
   private static String PSEP = File.pathSeparator;

   protected LinkedList<String> myJarnames = new LinkedList<String>();
   // special jars are ones we don't update but also don't remove
   protected LinkedList<String> mySpecialJarnames = new LinkedList<String>();
   protected LinkedList<String> myLibnames = new LinkedList<String>();
   protected File myLibDir;

   // Names of all jar files in the library list, for any system, and of the
   // native libraries for the current system. Unlike myJarnames and
   // myLibnames, these are not cleared, and are used to keep active
   // libraries from being removed by entries in the obsolete list.
   protected HashSet<String> myAllJarnames = new HashSet<String>();
   protected HashSet<String> myActiveLibnames = new HashSet<String>();
   // link names for native libraries that have them (see addLibrary)
   protected HashMap<String,String> myLinkNames = new HashMap<String,String>();
   // true if a library list has been read, without which obsolete libraries
   // are not removed, since the active libraries are unknown
   protected boolean myLibsRead = false;
   // jar files in the library list that have no system specifier, in the
   // order listed. These form the classpath (see bin/makeClasspath).
   protected LinkedList<String> myClasspathJarnames = new LinkedList<String>();
   // entries of the library list for the current system, by name
   protected HashMap<String,LibraryEntry> myEntries =
      new HashMap<String,LibraryEntry>();

   // obsolete jar files and native libraries for the current system
   protected LinkedList<String> myObsoleteJarnames = new LinkedList<String>();
   protected LinkedList<String> myObsoleteLibnames = new LinkedList<String>();
   protected boolean myObsoleteRead = false;

   public String getRemoteSource () {
      return myRemoteSource;
   }

   public static void setRemoteSource (String source) {
      if (source != null) {
         try {
            URIx uri = new URIx (source);
         }
         catch (URIxSyntaxException e) {
            throw new IllegalArgumentException ("Malformed URI: " + source);
         }
      }
      myRemoteSource = source;
   }

   /**
    * Returns the Maven repository used for entries with a {@code maven}
    * attribute.
    */
   public static String getMavenRepository () {
      return myMavenRepository;
   }

   /**
    * Sets the Maven repository used for entries with a {@code maven}
    * attribute. The default is {@link #DEFAULT_MAVEN_REPOSITORY}.
    */
   public static void setMavenRepository (String repo) {
      if (repo == null) {
         repo = DEFAULT_MAVEN_REPOSITORY;
      }
      else {
         try {
            new URIx (repo);
         }
         catch (URIxSyntaxException e) {
            throw new IllegalArgumentException ("Malformed URI: " + repo);
         }
         if (!repo.endsWith ("/")) {
            repo += "/";
         }
      }
      myMavenRepository = repo;
   }

   /**
    * Returns the library list entry for the library {@code name}, if it
    * was read for the current system, or {@code null} otherwise.
    */
   public LibraryEntry getEntry (String name) {
      return myEntries.get (name);
   }

   public void addLibrary (String libName) {
      if (libName.endsWith (".jar")) {
         myJarnames.add (libName);
         myAllJarnames.add (libName);
      }
      else {
         myLibnames.add (libName);
         myActiveLibnames.add (libName);
      }
   }

   /**
    * Adds a native library that is to be accessible through a link with
    * the name {@code linkName}, such as {@code libiomp5.so} for {@code
    * libiomp5.so.2026.1}. See {@link
    * NativeLibraryManager#verify(String,String)}.
    */
   public void addLibrary (String libName, String linkName) {
      addLibrary (libName);
      if (linkName != null) {
         myLinkNames.put (libName, linkName);
      }
   }

   /**
    * Returns the names of the jar files in the library list. For lists read
    * using {@link #readLibs}, this includes only jar files required for the
    * current system.
    */
   public List<String> getJarnames() {
      return Collections.unmodifiableList (myJarnames);
   }

   public void clearJars() {
      myJarnames.clear();
   }

   public void clearNativeLibs() {
      myLibnames.clear();
   }

   public void setLibDir (String dirPath) {
      myLibDir = new File (dirPath);
      if (!myLibDir.isDirectory()) {
         throw new IllegalArgumentException (
            myLibDir+" does not exist or is not a directory");
      }
   }

   public File getLibDir () {
      return myLibDir;
   }

   /**
    * Infers the default library folder from the location of this class: the
    * folder lib/ next to the folder containing it (bin/ for
    * bin/libraryInstaller.jar, or classes/ for ArtiSynth's compiled
    * classes). Returns lib/ in the current folder if the location cannot be
    * determined.
    */
   private static File inferLibDir() {
      try {
         CodeSource src =
            LibraryInstaller.class.getProtectionDomain().getCodeSource();
         if (src != null && src.getLocation() != null) {
            File loc = new File (src.getLocation().toURI());
            File dir = loc.isFile() ? loc.getParentFile() : loc;
            if (dir != null && dir.getAbsoluteFile().getParentFile() != null) {
               return new File (dir.getAbsoluteFile().getParentFile(), "lib");
            }
         }
      }
      catch (Exception e) {
         // fall through to default
      }
      return new File ("lib");
   }

   /**
    * Creates a new LibraryInstaller. The library folder is inferred from the
    * location of this class (see {@link #inferLibDir}), and can be reset
    * using {@link #setLibDir}. The folder is not checked here, so that an
    * alternate folder can still be set if the inferred one does not exist.
    */
   public LibraryInstaller () {
      myLibDir = inferLibDir();
      setRemoteSource ("https://www.artisynth.org/files/lib/");
      // ObjectSizeAgent.jar, if needed, is built internally
      mySpecialJarnames.add ("ObjectSizeAgent.jar");
   }
   
   private static void printUsage () {
      System.out.println ("Usage:\n");
      System.out.println (
         "   java artisynth.core.driver.LibraryInstaller [options]\n");
      System.out.println ("options:\n");
      System.out.println (
"-updateLibs             try to update libraries to latest versions\n"+
"-file <fileName>        use fileName instead of the default LIBRARIES file\n"+
"                        (with - indicating <stdin> and NONE no file)\n"+
"-lib <libName>          explicitly specify the name of a library\n" + 
"-remoteSource <url>     set the url used for obtaining the remote files\n" + 
"-ahome <dir>            use <dir>/lib as the library folder\n" +
"-systemType <type>      explcitly set the system type to Linux, Windows, etc.\n"+
"-syncEclipseClasses     update the jar file entries in Eclipse's .classpath\n"+
"                        file (in the parent of the library folder) to match\n"+
"                        the library list\n"+
"-syncEclipseClassesOnly update .classpath as for -syncEclipseClasses, without\n"+
"                        verifying, downloading or removing any libraries");
      System.out.println ("");
   }

   public static void main (String[] args) {

      LibraryInstaller installer = new LibraryInstaller();
      String libFileName = null;

      boolean updateLibs = false;
      boolean syncEclipseClasses = false;
      boolean syncEclipseClassesOnly = false;
      for (int i=0; i<args.length; i++) {
         if (args[i].equals ("-updateLibs")) {
            updateLibs = true;
         }
         else if (args[i].equals ("-syncEclipseClasses")) {
            syncEclipseClasses = true;
         }
         else if (args[i].equals ("-syncEclipseClassesOnly")) {
            syncEclipseClasses = true;
            syncEclipseClassesOnly = true;
         }
         else if (args[i].equals ("-help")) {
            printUsage();
            System.exit(0);
         }
         else if (args[i].equals ("-file")) {
            if (++i == args.length) {
               System.out.println (
                  "Option -file requires an additional argument");
               System.exit(1);
            }
            else if (args[i].equalsIgnoreCase ("NONE")) {
               libFileName = "NONE";
            }
            else if (args[i].equals ("-")) {
               libFileName = "-";
            }
            else {
               libFileName = args[i];
            }
         }
         else if (args[i].equals ("-lib")) {
            if (++i == args.length) {
               System.out.println (
                  "Option -file requires an additional argument");
               System.exit(1);
            }
            installer.addLibrary (args[i]);
         }
         else if (args[i].equals ("-ahome")) {
            if (++i == args.length) {
               System.out.println (
                  "Option -ahome requires an additional argument");
               System.exit(1);
            }
            installer.setLibDir (args[i]+SEP+"lib");
         }
         else if (args[i].equals ("-remoteSource")) {
            if (++i == args.length) {
               System.out.println (
                  "Option -remoteSource requires an additional argument");
               System.exit(1);
            }
            installer.setRemoteSource (args[i]);
         }
         else if (args[i].equals ("-systemType")) {
            if (++i == args.length) {
               System.out.println (
                  "Option -systemType requires an additional argument");
               System.exit(1);
            }
            SystemType sysType = NativeLibraryManager.getSystemType(args[i]);
            if (sysType == null || sysType == SystemType.Unknown) {
               System.out.println ("Unknown systemType: '"+args[i]+"'");
               System.exit(1); 
            }
            if (sysType.getSubTypes().length > 0) {
               System.out.println (
                  "Generic systemType '"+args[i]+"' not permitted");
               System.exit(1); 
            }
            NativeLibraryManager.setSystemType (sysType);
         }
         else {
            System.out.println ("Unrecognized option "+ args[i]);
            printUsage();
            System.exit(1); 
         }
      }
      if (!installer.getLibDir().isDirectory()) {
         System.out.println (
            "Error: library folder "+installer.getLibDir()+
            " does not exist or is not a directory");
         System.exit(1);
      }
      try {
         if ("-".equals (libFileName)) {
            installer.readLibs (null); // null indicates use standard input
         }
         else if (!"NONE".equals (libFileName)) {
            File file;
            if (libFileName == null) {
               file = new File (installer.getLibDir(), "LIBRARIES");
            }
            else {
               file = new File (libFileName);
            }
            if (!file.canRead()) {
               System.out.println (
                  "Warning: can't find or access file "+file+", ignoring");
            }
            else {
               installer.readLibs (file);
            }
         }
         boolean allOK = true;
         if (syncEclipseClasses) {
            // done first since it depends only on the library list
            File cpfile = new File (
               installer.getLibDir().getAbsoluteFile().getParentFile(),
               ".classpath");
            try {
               if (installer.updateEclipseClasspath (cpfile)) {
                  System.out.println (
                     "Notice: updated "+cpfile.getName()+
                     " from the library list");
               }
            }
            catch (IOException e) {
               System.out.println ("Warning: "+e.getMessage());
               allOK = false;
            }
            if (syncEclipseClassesOnly) {
               System.exit (allOK ? 0 : 1);
            }
         }
         if (installer.verifyJars (updateLibs) == -1) {
            allOK = false;
         }
         if (installer.verifyNativeLibs (updateLibs) == -1) {
            allOK = false;
         }
         // remove old versions after downloading, since removal requires
         // the current version to be present
         installer.removeOldJars();
         installer.removeOldNativeLibs();
         if (!allOK) {
            // non-zero exit lets callers (e.g., make) know to try again
            System.exit(1);
         }
      }
      catch (Exception e) {
         if (installer.isConnectionException(e) ||
             e instanceof IOException ||
             e instanceof FileTransferCancelledException) {
            // expected kinds of failure, such as an unreadable LIBRARIES
            // file, for which a stack trace is just noise
            System.out.println ("Error: "+messageOf(e));
         }
         else {
            e.printStackTrace();
         }
         System.exit(1); 
      }
   }
   
   /**
    * Returns a short name for a file in the library folder, for use in
    * messages, consisting of the file name preceded by the name of the
    * library folder (e.g., "lib/jsoup-1.11.2.jar"). Full paths are long
    * enough that they tend to scroll console windows to the right, hiding
    * the start of the lines.
    */
   private String displayName (File file) {
      return myLibDir.getName()+"/"+file.getName();
   }

   /**
    * Verify that all native libraries are present and, if requested, updated.
    * 
    * @param updateLibs if {@code true}, verifies that each library
    * is the most recent, and downloads it if it isn't.
    * @return number of libraries actually downloaded, or -1 if
    * an error was encountered.
    */
   public int verifyNativeLibs (boolean updateLibs) throws Exception {
      boolean allOK = true;
      int numDownloads = 0;
      if (myLibnames.size() > 0) {
         // only set when needed, since it creates the system's native
         // library folder (e.g., lib/Windows64)
         NativeLibraryManager.setLibDir (myLibDir.toString());
         int oldFlags = NativeLibraryManager.getFlags();
         int newFlags = NativeLibraryManager.VERBOSE;
         if (updateLibs) {
            newFlags |= NativeLibraryManager.UPDATE;
         }
         NativeLibraryManager.setFlags (newFlags);         
         for (String libname : myLibnames) {
            try {
               String linkName = myLinkNames.get (libname);
               int status = (linkName != null ?
                  NativeLibraryManager.verify (libname, linkName) :
                  NativeLibraryManager.verify (libname));
               if (status == 1) {
                  numDownloads++;
               }
            }
            catch (Exception e) {
               if (isConnectionException (e)) {
                  throw e;
               }
               System.out.println ("Error installing or updating "+libname+":");
               System.out.println (messageOf (e));
               allOK = false;
            }
         }
         NativeLibraryManager.setFlags (oldFlags);
      }
      return allOK ? numDownloads : -1;
   }

   /**
    * Returns {@code true} if {@code e} indicates that a server could not be
    * reached or did not respond properly, i.e., if it or an exception in its
    * cause chain is a {@link FileTransferConnectionException}. Such failures
    * usually affect every file, so library installation stops when one
    * occurs.
    */
   public boolean isConnectionException (Exception e) {
      return FileTransferConnectionException.find (e) != null;
   }

   /**
    * Creates a FileManager for downloading jar files into the library
    * folder, reporting progress to {@code listener}.
    */
   private FileManager createFileManager (FileTransferListener listener) {
      FileManager grabber = new FileManager();
      // INFO omits FileManager's debug messages, such as "Downloading
      // file <url> to <path>", which duplicate the listener's messages
      grabber.setVerbosityLevel (LogLevel.INFO);
      if (listener != null) {
         grabber.addTransferListener(listener);
      }
      grabber.getTransferMonitor().setPollSleep(100);  // 100ms
      grabber.setDownloadDir (myLibDir);
      grabber.setRemoteSource (myRemoteSource);
      return grabber;
   }

   /**
    * Returns the entries of the on-demand jar files in the library list
    * for the current system, in the order they were listed.
    *
    * @return on-demand entries for the current system
    */
   public List<LibraryEntry> getOnDemandEntries() {
      LinkedList<LibraryEntry> entries = new LinkedList<>();
      for (String jarname : myJarnames) {
         LibraryEntry entry = myEntries.get (jarname);
         if (entry != null && entry.isOnDemand()) {
            entries.add (entry);
         }
      }
      return entries;
   }

   /**
    * Returns {@code true} if the jar file {@code jarname} is present in the
    * library folder and, if its entry has a pinned SHA-256 hash, matches
    * that hash. No server is contacted.
    *
    * @param jarname name of the jar file
    * @return {@code true} if the jar file is present and valid
    */
   public boolean jarIsPresent (String jarname) throws IOException {
      File jfile = new File (myLibDir, jarname);
      if (!jfile.isFile()) {
         return false;
      }
      LibraryEntry entry = myEntries.get (jarname);
      if (entry != null && entry.getSha256() != null) {
         return Hasher.sha256 (jfile).equalsIgnoreCase (entry.getSha256());
      }
      return true;
   }

   /**
    * Downloads the jar file {@code jarname}, which should be in the library
    * list, into the library folder, replacing any existing copy. Older
    * versions of it are then removed. This is used to install on-demand
    * jar files.
    *
    * <p>The download can be cancelled by interrupting the calling thread,
    * in which case a {@link FileTransferCancelledException} is thrown.
    * Connection and server failures are reported by exceptions that
    * contain a {@link FileTransferConnectionException} (see {@link
    * #isConnectionException}).
    *
    * @param jarname name of the jar file
    * @param listener if not {@code null}, receives progress events
    * (which are sent from a different thread)
    */
   public void installJar (String jarname, FileTransferListener listener)
      throws Exception {
      if (!myJarnames.contains (jarname)) {
         throw new IllegalArgumentException (
            "Jar file "+jarname+" is not in the library list");
      }
      downloadJar (createFileManager (listener), jarname);
      removeOldJars();
   }

   /**
    * Verify that all jar files are present and, if requested, updated.
    * 
    * @param updateLibs if {@code true}, verifies that each jar file
    * is the most recent, and downloads it if it isn't.
    * @return number of jar files actually downloaded, or -1 if
    * an error was encountered.
    */
   public int verifyJars (boolean updateLibs) throws Exception {
      boolean allOK = true;
      int numDownloads = 0;
      if (myJarnames.size() > 0) {
         FileManager grabber =
            createFileManager (new DefaultConsoleFileTransferListener());
         for (String jarname : myJarnames) {
            File jfile = new File (myLibDir, jarname);
            LibraryEntry entry = myEntries.get (jarname);
            if (!jfile.exists()) {
               if (entry != null && entry.isOnDemand()) {
                  continue; // installed only when requested
               }
               try {
                  downloadJar (grabber, jarname);
                  numDownloads++;
                  System.out.println (
                     "Downloaded jar file "+displayName(jfile));
               }
               catch (Exception e) {
                  if (isConnectionException (e) ||
                      e instanceof FileTransferCancelledException) {
                     throw e;
                  }
                  System.out.println (
                     "Failed to download jar file "+displayName(jfile)+":");
                  System.out.println (messageOf (e));
                  allOK = false;
               }
            }
            else if (updateLibs) {
               try {
                  if (!jarIsCurrent (grabber, jarname)) {
                     downloadJar (grabber, jarname);
                     numDownloads++;
                  }
                  System.out.println (
                     "Updated jar file "+displayName(jfile));
               }
               catch (Exception e) {
                  if (isConnectionException (e) ||
                      e instanceof FileTransferCancelledException) {
                     throw e;
                  }
                  System.out.println (
                     "Failed to update jar file "+displayName(jfile)+":");
                  System.out.println (messageOf (e));
               }
            }
         }
      }
      return allOK ? numDownloads : -1;
   }

   /**
    * Returns {@code true} if the jar file {@code jarname} in the library
    * folder is current. If its entry has a pinned SHA-256 hash, the file's
    * hash is compared with it; otherwise, its SHA-1 hash is compared with
    * that of the file on the ArtiSynth file server.
    */
   private boolean jarIsCurrent (FileManager grabber, String jarname)
      throws IOException {
      LibraryEntry entry = myEntries.get (jarname);
      if (entry != null && entry.getSha256() != null) {
         String hash = Hasher.sha256 (new File (myLibDir, jarname));
         return hash.equalsIgnoreCase (entry.getSha256());
      }
      else {
         return grabber.equalsHash (jarname);
      }
   }

   /**
    * Returns the URL from which the jar file {@code jarname} is obtained:
    * the URL given by its {@code url} attribute, the Maven repository URL
    * implied by its {@code maven} attribute, or the file's URL on the remote
    * source (normally the ArtiSynth file server).
    */
   public String getSourceUrl (String jarname) {
      LibraryEntry entry = myEntries.get (jarname);
      if (entry != null && entry.getUrl() != null) {
         return entry.getUrl();
      }
      else if (entry != null && entry.getMavenGroup() != null) {
         return getMavenUrl (entry.getMavenGroup(), jarname);
      }
      else {
         String src = myRemoteSource;
         return (src.endsWith ("/") ? src : src+"/") + jarname;
      }
   }

   /**
    * Downloads the jar file {@code jarname} into the library folder. If its
    * entry has a pinned SHA-256 hash, the file is downloaded to a temporary
    * file, which is moved into place only if its hash matches.
    */
   private void downloadJar (FileManager grabber, String jarname)
      throws Exception {
      LibraryEntry entry = myEntries.get (jarname);
      if (entry == null || entry.getSha256() == null) {
         grabber.getRemote (jarname);
         return;
      }
      String url = getSourceUrl (jarname);
      File jfile = new File (myLibDir, jarname);
      // absolute, since FileManager resolves relative files against its
      // download folder
      File tmp = new File (myLibDir, jarname+".download").getAbsoluteFile();
      try {
         grabber.getRemote (tmp, new URIx (url));
         String hash = Hasher.sha256 (tmp);
         if (!hash.equalsIgnoreCase (entry.getSha256())) {
            throw new IOException (
               "SHA-256 hash of "+url+" does not match the library list");
         }
         try {
            try {
               Files.move (
                  tmp.toPath(), jfile.toPath(),
                  StandardCopyOption.ATOMIC_MOVE,
                  StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException e) {
               Files.move (
                  tmp.toPath(), jfile.toPath(),
                  StandardCopyOption.REPLACE_EXISTING);
            }
         }
         catch (java.nio.file.FileSystemException e) {
            // the message of these exceptions usually gives only the file
            // names, so describe the failure instead
            throw new IOException (
               "Can't replace "+displayName(jfile)+": "+fileErrorReason(e), e);
         }
      }
      finally {
         tmp.delete(); // no effect if moved
      }
   }

   /**
    * Returns the reason for a {@code java.nio.file.FileSystemException}. Its
    * message usually gives only the file names involved, and the reason is
    * often {@code null}; in particular, on Windows, replacing a file that is
    * open in another program gives an {@code AccessDeniedException} with no
    * reason.
    */
   static String fileErrorReason (java.nio.file.FileSystemException e) {
      if (e.getReason() != null) {
         return e.getReason();
      }
      else if (e instanceof AccessDeniedException) {
         return "access denied (it may be in use by another program)";
      }
      else {
         return e.getClass().getSimpleName();
      }
   }

   /**
    * Returns the message of an exception for printing, or its class name if
    * it has no message.
    */
   static String messageOf (Throwable e) {
      if (e instanceof java.nio.file.FileSystemException) {
         java.nio.file.FileSystemException fe =
            (java.nio.file.FileSystemException)e;
         return fe.getMessage() + ": " + fileErrorReason (fe);
      }
      return e.getMessage() != null ? e.getMessage() : e.toString();
   }

   /**
    * Splits a jar file name of the form {@code
    * <artifactId>-<version>[-<classifier>].jar} into its Maven artifact id,
    * version and classifier, where the version is found as described for
    * {@link #getJarStem}. The classifier is {@code null} if there is none.
    *
    * @return artifact id, version and classifier, or {@code null} if the
    * name has no version
    */
   static String[] getMavenCoordinates (String jarname) {
      String name = jarname;
      if (name.endsWith (".jar")) {
         name = name.substring (0, name.length()-4);
      }
      String[] fields = name.split ("-", -1);
      int i0 = 1;
      while (i0 < fields.length && !fields[i0].matches ("[0-9][0-9.]*")) {
         i0++;
      }
      if (i0 == fields.length) {
         return null;
      }
      int i1 = i0+1;
      while (i1 < fields.length && fields[i1].matches ("[0-9][0-9.]*")) {
         i1++;
      }
      String[] coords = new String[3];
      coords[0] = joinFields (fields, 0, i0);
      coords[1] = joinFields (fields, i0, i1);
      coords[2] = (i1 < fields.length ?
                   joinFields (fields, i1, fields.length) : null);
      return coords;
   }

   private static String joinFields (String[] fields, int i0, int i1) {
      StringBuilder sb = new StringBuilder();
      for (int i=i0; i<i1; i++) {
         if (i > i0) {
            sb.append ('-');
         }
         sb.append (fields[i]);
      }
      return sb.toString();
   }

   /**
    * Returns the URL of a jar file in the Maven repository (see {@link
    * #setMavenRepository}), given its group id and file name.
    */
   static String getMavenUrl (String groupId, String jarname) {
      String[] coords = getMavenCoordinates (jarname);
      if (coords == null) {
         throw new IllegalArgumentException (
            "Jar file name '"+jarname+"' has no version");
      }
      return (myMavenRepository + groupId.replace ('.', '/') + "/" +
              coords[0] + "/" + coords[1] + "/" + jarname);
   }

   /**
    * Returns the stem of a jar file name, which is the name with its
    * ".jar" suffix and any version information removed. The name is
    * divided into fields separated by '-', and the version information is
    * the first run of fields (after the first field) that consist solely of
    * digits and '.'. For example, the stems of
    * <pre>
    *   jogl-all-2.6.0.jar
    *   jogl-all-2.6.0-natives-macosx-universal.jar
    *   jython.jar
    * </pre>
    * are {@code jogl-all}, {@code jogl-all-natives-macosx-universal}, and
    * {@code jython}.
    */
   static String getJarStem (String jarname) {
      String[] coords = getMavenCoordinates (jarname);
      if (coords == null) {
         // no version information
         return (jarname.endsWith (".jar") ?
                 jarname.substring (0, jarname.length()-4) : jarname);
      }
      return coords[2] != null ? coords[0]+"-"+coords[2] : coords[0];
   }

   /**
    * Removes older versions of the jar files in the library list. A jar file
    * in the library folder is removed if it is not in the library list, but
    * has the same stem (see {@link #getJarStem}) as a jar file that is in the
    * list and is present in the folder. For example, if the list contains
    * {@code jogl-all-2.6.0.jar}, then {@code jogl-all-2.5.0.jar} would be
    * removed, but only if {@code jogl-all-2.6.0.jar} is present. This should
    * therefore be called after {@link #verifyJars}, so that an older version
    * can still be used if a download fails.
    *
    * <p>Jar files whose stems match nothing in the list are left alone, as
    * are files that cannot be deleted (which can happen on Windows if they
    * are in use by another process, such as a running instance of
    * ArtiSynth). A warning is printed for the latter.
    *
    * <p>Jar files listed in the obsolete list (see {@link #readObsolete})
    * are also removed, unless their stems match the stem of a jar file in
    * the library list (for any system), or they are special jar files.
    *
    * @return number of jar files actually removed
    */
   public int removeOldJars() {
      HashMap<String,String> currentJars = new HashMap<>();
      for (String jarname : myJarnames) {
         if (new File (myLibDir, jarname).exists()) {
            currentJars.put (getJarStem (jarname), jarname);
         }
      }
      int numRemoved = 0;
      String[] fnames = myLibDir.list();
      if (fnames == null) {
         return 0;
      }
      for (String fname : fnames) {
         if (!fname.endsWith (".jar") ||
             myJarnames.contains (fname) ||
             mySpecialJarnames.contains (fname)) {
            continue;
         }
         String replacement = currentJars.get (getJarStem (fname));
         if (replacement != null) {
            try {
               Files.delete (new File (myLibDir, fname).toPath());
               System.out.println (
                  "Notice: removed old jar file 'lib/"+fname+
                  "', replaced by 'lib/"+replacement+"'");
               numRemoved++;
            }
            catch (Exception e) {
               System.out.println (
                  "Warning: can't remove old jar file 'lib/"+fname+
                  "', replaced by 'lib/"+replacement+"':\n" + e);
               System.out.println (
                  "It may be in use by another program; "+
                  "if this persists, remove it manually");
            }
         }
      }
      numRemoved += removeObsoleteJars();
      return numRemoved;
   }

   /**
    * Removes the jar files in the obsolete list, except for those whose
    * stems match the stem of a jar file in the library list (for any
    * system), and special jar files.
    */
   private int removeObsoleteJars() {
      maybeReadObsolete();
      if (!myLibsRead || myObsoleteJarnames.isEmpty()) {
         return 0;
      }
      HashSet<String> activeStems = new HashSet<>();
      for (String jarname : myAllJarnames) {
         activeStems.add (getJarStem (jarname));
      }
      File[] files = myLibDir.listFiles();
      if (files == null) {
         return 0;
      }
      int numRemoved = 0;
      for (File file : files) {
         String fname = file.getName();
         if (file.isDirectory() ||
             !fname.endsWith (".jar") ||
             mySpecialJarnames.contains (fname) ||
             activeStems.contains (getJarStem (fname))) {
            continue;
         }
         for (String name : myObsoleteJarnames) {
            if (NativeLibraryManager.wildcardMatches (name, fname)) {
               try {
                  Files.delete (file.toPath());
                  System.out.println (
                     "Notice: removed obsolete jar file 'lib/"+fname+"'");
                  numRemoved++;
               }
               catch (Exception e) {
                  System.out.println (
                     "Warning: can't remove obsolete jar file 'lib/"+fname+
                     "':\n" + e);
                  System.out.println (
                     "It may be in use by another program; "+
                     "if this persists, remove it manually");
               }
               break;
            }
         }
      }
      return numRemoved;
   }

   /**
    * Removes older versions of the native libraries in the library list.
    * See {@link NativeLibraryManager#removeOlderVersions} for details. This
    * should be called after {@link #verifyNativeLibs}.
    *
    * <p>Native libraries listed in the obsolete list (see {@link
    * #readObsolete}) are also removed, unless they are libraries in the
    * library list or their links. An exactly named obsolete library is
    * removed even if another version of it is in the library list. See {@link
    * NativeLibraryManager#removeObsoleteLibraries} for details.
    *
    * @return number of library files actually removed
    */
   public int removeOldNativeLibs() {
      int numRemoved = 0;
      maybeReadObsolete();
      boolean removeObsolete = (myLibsRead && !myObsoleteLibnames.isEmpty());
      if (myLibnames.size() > 0 || removeObsolete) {
         NativeLibraryManager.setLibDir (myLibDir.toString());
      }
      for (String libname : myLibnames) {
         numRemoved += NativeLibraryManager.removeOlderVersions (libname);
      }
      if (removeObsolete) {
         numRemoved += NativeLibraryManager.removeObsoleteLibraries (
            myObsoleteLibnames, myActiveLibnames, myLinkNames.values());
      }
      return numRemoved;
   }



   /**
    * Adds a library from the library list if it is required for the current
    * system.
    *
    * @return {@code true} if the library was added
    */
   protected boolean maybeAddLibrary (
      String libName, SystemType sysType, String linkName) {

      if (sysType != null) {
         if (!NativeLibraryManager.getSystemType().isInstanceOf (sysType)) {
            return false;
         }
      }
      if (!libName.endsWith (".jar")) {
         if (NativeLibraryManager.libraryMatchesSystem (libName)) {
            addLibrary (libName, linkName);
            return true;
         }
         else if (sysType != null) {
            System.out.println (
               "Warning: library "+libName+
               " does not match system "+sysType+", ignoring");
         }
         return false;
      }
      else {
         addLibrary (libName);         
         return true;
      }
   }

   /**
    * Returns true if {@code name} is a valid name for an obsolete jar file:
    * it must end in ".jar", contain no path separators, and any '*'
    * wildcard must be preceded by at least one other character.
    */
   protected boolean isValidObsoleteJarname (String name) {
      return (name.endsWith (".jar") &&
              !name.contains ("/") && !name.contains ("\\") &&
              name.indexOf ('*') != 0);
   }

   protected void addObsolete (String name, int lineno) throws IOException {
      if (name.endsWith (".jar")) {
         if (!isValidObsoleteJarname (name)) {
            throw new IOException (
               "Invalid obsolete jar file name '"+name+"', line "+lineno);
         }
         myObsoleteJarnames.add (name);
      }
      else {
         if (!NativeLibraryManager.isValidObsoleteName (name)) {
            throw new IOException (
               "Invalid obsolete library name '"+name+"', line "+lineno);
         }
         myObsoleteLibnames.add (name);
      }
   }

   /**
    * Returns {@code true} if a token of a library list line is an
    * attribute: either the keyword {@code ondemand}, or of the form {@code
    * key=value}.
    */
   private static boolean isAttribute (String tok) {
      return tok.equals ("ondemand") || tok.indexOf ('=') > 0;
   }

   /**
    * Parses an attribute token and stores its value in {@code entry}.
    */
   private void parseAttribute (LibraryEntry entry, String tok, int lineno)
      throws IOException {
      if (tok.equals ("ondemand")) {
         if (entry.myOnDemand) {
            throw new IOException (
               "Repeated attribute 'ondemand', line "+lineno);
         }
         entry.myOnDemand = true;
         return;
      }
      int idx = tok.indexOf ('=');
      String key = tok.substring (0, idx);
      String value = tok.substring (idx+1);
      if (value.length() == 0) {
         throw new IOException (
            "Missing value for attribute '"+key+"', line "+lineno);
      }
      String prev;
      if (key.equals ("link")) {
         prev = entry.myLinkName;
         entry.myLinkName = value;
      }
      else if (key.equals ("maven")) {
         if (!value.matches ("[A-Za-z0-9_.\\-]+")) {
            throw new IOException (
               "Invalid Maven group id '"+value+"', line "+lineno);
         }
         prev = entry.myMavenGroup;
         entry.myMavenGroup = value;
      }
      else if (key.equals ("url")) {
         try {
            if (new URIx (value).isRelative()) {
               throw new URIxSyntaxException ("relative URL");
            }
         }
         catch (URIxSyntaxException e) {
            throw new IOException (
               "Invalid URL '"+value+"', line "+lineno);
         }
         prev = entry.myUrl;
         entry.myUrl = value;
      }
      else if (key.equals ("sha256")) {
         if (!value.matches ("[0-9a-fA-F]{64}")) {
            throw new IOException (
               "Invalid SHA-256 hash '"+value+
               "' (expected 64 hex digits), line "+lineno);
         }
         prev = entry.mySha256;
         entry.mySha256 = value.toLowerCase();
      }
      else if (key.equals ("ondemand")) {
         throw new IOException (
            "Attribute 'ondemand' takes no value, line "+lineno);
      }
      else {
         throw new IOException (
            "Unknown attribute '"+key+"', line "+lineno);
      }
      if (prev != null) {
         throw new IOException (
            "Repeated attribute '"+key+"', line "+lineno);
      }
   }

   /**
    * Checks the attributes of a library list entry for consistency.
    */
   private void checkAttributes (LibraryEntry entry, int lineno)
      throws IOException {
      String name = entry.myName;
      boolean isJar = name.endsWith (".jar");
      if (entry.myLinkName != null) {
         if (isJar) {
            throw new IOException (
               "Link not allowed for '"+name+"', line "+lineno);
         }
         if (!NativeLibraryManager.isValidLinkName (name, entry.myLinkName)) {
            throw new IOException (
               "Invalid link name '"+entry.myLinkName+"' for library '"+name+
               "', line "+lineno);
         }
      }
      String jarAttr = null;
      if (entry.myOnDemand) {
         jarAttr = "ondemand";
      }
      else if (entry.myMavenGroup != null) {
         jarAttr = "maven";
      }
      else if (entry.myUrl != null) {
         jarAttr = "url";
      }
      else if (entry.mySha256 != null) {
         jarAttr = "sha256";
      }
      if (jarAttr != null && !isJar) {
         throw new IOException (
            "Attribute '"+jarAttr+"' only supported for jar files, line "+
            lineno);
      }
      if (entry.myOnDemand && entry.mySysType == null) {
         throw new IOException (
            "Attribute 'ondemand' requires a system specifier, line "+lineno);
      }
      if (entry.myMavenGroup != null && entry.myUrl != null) {
         throw new IOException (
            "Attributes 'maven' and 'url' can't both be given, line "+lineno);
      }
      if ((entry.myMavenGroup != null || entry.myUrl != null) &&
          entry.mySha256 == null) {
         throw new IOException (
            "Attribute '"+(entry.myUrl != null ? "url" : "maven")+
            "' requires a 'sha256' attribute, line "+lineno);
      }
      if (entry.myMavenGroup != null && getMavenCoordinates (name) == null) {
         throw new IOException (
            "Jar file name '"+name+"' has no version, as required by "+
            "attribute 'maven', line "+lineno);
      }
   }

   /**
    * Reads one line of a library or obsolete list. Each line contains a
    * library name, optionally preceded by a system specifier and followed
    * by attributes (see {@link LibraryEntry}). The character '#' comments
    * out the rest of the line.
    */
   protected void readLine (String line, int lineno, boolean obsolete)
      throws IOException {

      int cidx = line.indexOf ('#');
      if (cidx != -1) {
         line = line.substring (0, cidx);
      }
      line = line.trim();
      if (line.length() == 0) {
         return; // empty line
      }
      String[] toks = line.split ("\\s+");
      String word1 = null;
      String word2 = null;
      int k = 0;
      for ( ; k<toks.length && !isAttribute(toks[k]); k++) {
         if (word1 == null) {
            word1 = toks[k];
         }
         else if (word2 == null) {
            word2 = toks[k];
         }
         else {
            throw new IOException (
               "Unexpected token '"+toks[k]+"', line "+lineno);
         }
      }
      if (word1 == null) {
         throw new IOException (
            "Attribute '"+toks[0]+"' must follow a library name, line "+
            lineno);
      }
      SystemType sysType = null;
      String name = word1;
      if (word2 != null) {
         sysType = NativeLibraryManager.getSystemType (word1);
         if (sysType == SystemType.Unknown || sysType == null) {
            throw new IOException (
                "Illegal system specifier '"+word1+"', line "+lineno);
         }
         name = word2;
      }
      LibraryEntry entry = new LibraryEntry (name);
      entry.mySysType = sysType;
      for ( ; k<toks.length; k++) {
         if (!isAttribute (toks[k])) {
            throw new IOException (
               "Unexpected token '"+toks[k]+"', line "+lineno);
         }
         if (obsolete) {
            throw new IOException (
               "Attributes not allowed for obsolete library '"+name+
               "', line "+lineno);
         }
         parseAttribute (entry, toks[k], lineno);
      }
      if (obsolete) {
         if (sysType == null ||
             NativeLibraryManager.getSystemType().isInstanceOf (sysType)) {
            addObsolete (name, lineno);
         }
      }
      else {
         if (name.contains ("*")) {
            throw new IOException (
               "Wildcard not allowed in library name '"+name+
               "', line "+lineno);
         }
         checkAttributes (entry, lineno);
         if (name.endsWith (".jar")) {
            myAllJarnames.add (name);
            if (sysType == null) {
               myClasspathJarnames.add (name);
            }
         }
         if (maybeAddLibrary (name, sysType, entry.myLinkName)) {
            myEntries.put (name, entry);
         }
      }
   }

   /**
    * Updates the jar file entries of an Eclipse .classpath file so that they
    * match the jar files in the library list that have no system specifier
    * (i.e., the jar files that form ArtiSynth's classpath; see
    * bin/makeClasspath). All existing entries for jar files in lib/ are
    * removed, and entries for the listed jar files are inserted, in the
    * listed order, where the first removed entry was (or before the output
    * entry if there were none). A new entry keeps the attributes (such as
    * javadoc locations) of any removed entry whose jar file has the same
    * stem (see {@link #getJarStem}). Each entry is also given the attribute
    * {@code optional="true"}, so that Eclipse does not flag the project as
    * having build path errors when the jar file is missing (as it is in a
    * fresh checkout, before the libraries are installed). Other entries, and
    * the file's
    * formatting, are left unchanged, and the file is rewritten only if its
    * contents change, so that Eclipse is not triggered to rebuild
    * needlessly. Nothing is done if no library list has been read.
    *
    * @param cpfile .classpath file to update
    * @return {@code true} if the file was changed
    */
   public boolean updateEclipseClasspath (File cpfile) throws IOException {
      if (!myLibsRead) {
         return false;
      }
      String text;
      try {
         text = new String (
            Files.readAllBytes (cpfile.toPath()), StandardCharsets.UTF_8);
      }
      catch (IOException e) {
         throw new IOException ("Can't read "+cpfile+": "+e, e);
      }
      String eol = text.contains ("\r\n") ? "\r\n" : "\n";
      // matches a complete classpathentry element, together with its
      // indentation and trailing line ending
      Pattern entryPat = Pattern.compile (
         "([ \\t]*)<classpathentry\\b([^>]*?)(/>|>.*?</classpathentry>)"+
         "[ \\t]*(\\r?\\n)?", Pattern.DOTALL);
      Pattern libPathPat = Pattern.compile (
         "\\bpath=\"lib/([^\"/\\\\]+\\.jar)\"");
      Pattern libKindPat = Pattern.compile ("\\bkind=\"lib\"");
      Pattern outputKindPat = Pattern.compile ("\\bkind=\"output\"");

      HashMap<String,String> oldEntries = new HashMap<>(); // stem -> entry
      HashMap<String,String> oldPaths = new HashMap<>();   // stem -> jarname
      StringBuilder head = new StringBuilder();
      StringBuilder tail = null; // text following the insertion point
      String indent = null;
      int outputIdx = -1;        // insertion point if no lib entries found
      int last = 0;
      Matcher m = entryPat.matcher (text);
      while (m.find()) {
         StringBuilder buf = (tail != null ? tail : head);
         buf.append (text, last, m.start());
         last = m.end();
         String attrs = m.group(2);
         Matcher pm = libPathPat.matcher (attrs);
         if (libKindPat.matcher(attrs).find() && pm.find()) {
            String stem = getJarStem (pm.group(1));
            if (!oldEntries.containsKey (stem)) {
               oldEntries.put (stem, m.group());
               oldPaths.put (stem, pm.group(1));
            }
            if (tail == null) {
               indent = m.group(1);
               tail = new StringBuilder();
            }
         }
         else {
            if (tail == null && outputIdx == -1 &&
                outputKindPat.matcher(attrs).find()) {
               outputIdx = head.length();
            }
            buf.append (m.group());
         }
      }
      if (tail == null) {
         tail = new StringBuilder();
         int idx = outputIdx;
         if (idx == -1) {
            idx = head.lastIndexOf ("</classpath>");
            if (idx != -1) {
               idx = head.lastIndexOf ("\n", idx)+1;
            }
         }
         if (idx == -1) {
            throw new IOException (
               "Can't update "+cpfile+": no </classpath> element");
         }
         tail.append (head, idx, head.length());
         head.setLength (idx);
      }
      tail.append (text, last, text.length());
      if (indent == null) {
         indent = "\t";
      }
      StringBuilder newText = head;
      for (String jarname : myClasspathJarnames) {
         String stem = getJarStem (jarname);
         String entry = oldEntries.remove (stem);
         if (entry != null) {
            // keep the old entry, with the path updated
            entry = entry.replace (
               "path=\"lib/"+oldPaths.get(stem)+"\"",
               "path=\"lib/"+jarname+"\"");
            if (!entry.endsWith ("\n")) {
               entry += eol;
            }
         }
         else {
            entry = indent+"<classpathentry exported=\"true\" kind=\"lib\" "+
               "path=\"lib/"+jarname+"\"/>"+eol;
         }
         newText.append (addOptionalAttribute (entry, indent, eol));
      }
      newText.append (tail);
      String newStr = newText.toString();
      if (newStr.equals (text)) {
         return false;
      }
      try {
         Files.write (cpfile.toPath(), newStr.getBytes (StandardCharsets.UTF_8));
      }
      catch (IOException e) {
         throw new IOException ("Can't write "+cpfile+": "+e, e);
      }
      return true;
   }

   /**
    * Adds the attribute {@code optional="true"} to a .classpath entry, if it
    * does not already have an {@code optional} attribute. Nested elements are
    * indented by one tab more than their parent, as Eclipse does.
    *
    * @param entry complete classpathentry element, with its indentation and
    * trailing line ending
    * @param indent indentation of the element
    * @param eol line ending used in the file
    * @return entry with the attribute added
    */
   private String addOptionalAttribute (
      String entry, String indent, String eol) {
      if (entry.contains ("name=\"optional\"")) {
         return entry;
      }
      String attr = "<attribute name=\"optional\" value=\"true\"/>";
      int idx;
      if ((idx = entry.indexOf ("</attributes>")) != -1) {
         // add to the existing attributes element
         int lineStart = entry.lastIndexOf ('\n', idx)+1;
         String attrsIndent = entry.substring (lineStart, idx);
         return (entry.substring (0, lineStart)+
                 attrsIndent+"\t"+attr+eol+entry.substring (lineStart));
      }
      String attrs =
         indent+"\t<attributes>"+eol+
         indent+"\t\t"+attr+eol+
         indent+"\t</attributes>"+eol;
      if ((idx = entry.indexOf ("</classpathentry>")) != -1) {
         // insert an attributes element before the closing tag
         int lineStart = entry.lastIndexOf ('\n', idx)+1;
         return (entry.substring (0, lineStart)+attrs+
                 entry.substring (lineStart));
      }
      // self-closing element: open it up to hold an attributes element
      idx = entry.lastIndexOf ("/>");
      return (entry.substring (0, idx)+">"+eol+attrs+
              indent+"</classpathentry>"+entry.substring (idx+2));
   }

   /**
    * Reads the library list from a file (in the format of lib/LIBRARIES),
    * or from standard input if {@code file} is {@code null}.
    */
   public void readLibs (File file) throws IOException {
      readFile (file, /*obsolete=*/false);
      myLibsRead = true;
   }

   /**
    * Reads the obsolete list from a file (in the format of lib/OBSOLETE),
    * or from standard input if {@code file} is {@code null}. Each line
    * contains the name of an obsolete jar file or native library, optionally
    * preceded by a system specifier, as in lib/LIBRARIES. Names may contain
    * '*' wildcards. If no obsolete list is read before {@link
    * #removeOldJars} or {@link #removeOldNativeLibs} is called, then
    * OBSOLETE in the library folder is read if present.
    */
   public void readObsolete (File file) throws IOException {
      myObsoleteRead = true;
      try {
         readFile (file, /*obsolete=*/true);
      }
      catch (IOException e) {
         myObsoleteJarnames.clear();
         myObsoleteLibnames.clear();
         throw e;
      }
   }

   private void maybeReadObsolete() {
      if (!myObsoleteRead) {
         File file = new File (myLibDir, "OBSOLETE");
         if (file.canRead()) {
            try {
               readObsolete (file);
            }
            catch (IOException e) {
               System.out.println (
                  "Warning: "+e.getMessage()+"; ignoring obsolete libraries");
            }
         }
         myObsoleteRead = true;
      }
   }

   private void readFile (File file, boolean obsolete) throws IOException {
      BufferedReader reader;
      if (file == null) {
         // open from standard input
         reader = new BufferedReader (new InputStreamReader (System.in));
      }
      else {
         reader = new BufferedReader (new FileReader (file));
      }
      try {
         String line;
         int lineno = 0;
         while ((line = reader.readLine()) != null) {
            readLine (line, ++lineno, obsolete);
         }
      }
      catch (Exception e) {
         if (file == null) {
            throw new IOException (
               "Error reading input: " + e.getMessage(), e);
         }
         else {
            throw new IOException (
               "Error reading file "+file+": "+e.getMessage(), e);
         }
      }
      finally {
         if (file != null) {
            reader.close();
         }
      }
   }
}
