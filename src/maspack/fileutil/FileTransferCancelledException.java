/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.fileutil;

/**
 * Thrown when a file transfer is cancelled, either because cancellation was
 * requested (see {@link FileManager#setCancelRequested}) or because the
 * transferring thread was interrupted.
 */
public class FileTransferCancelledException extends FileTransferException {
   private static final long serialVersionUID = 1L;

   public FileTransferCancelledException (String msg) {
      super (msg);
   }
}
