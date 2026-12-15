/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.io.File;

/**
 * Thrown by {@link CSGBuilder} when an operation fails and the failure
 * policy is {@link CSGBuilder.FailurePolicy#THROW}, or when the engine
 * throws an exception and no previous result can be kept.
 */
public class CSGException extends RuntimeException {

   private static final long serialVersionUID = 1L;

   private int myStep;
   private CSGStats myStats;
   private File[] myErrorFiles;

   CSGException (
      String msg, int step, CSGStats stats, File[] errorFiles,
      Throwable cause) {
      super (msg, cause);
      myStep = step;
      myStats = stats;
      myErrorFiles = errorFiles;
   }

   /**
    * Returns the index of the failed step in the builder's current chain,
    * or -1 if the failed operation was not part of the chain (such as
    * {@link CSGBuilder#clip}).
    *
    * @return failed step index, or -1
    */
   public int getStep() {
      return myStep;
   }

   /**
    * Returns the stats of the failed operation.
    *
    * @return stats of the failed operation
    */
   public CSGStats getStats() {
      return myStats;
   }

   /**
    * Returns the files to which the inputs of the failed operation were
    * written, or {@code null} if none were written.
    *
    * @return error files, or {@code null}
    */
   public File[] getErrorFiles() {
      return myErrorFiles;
   }
}
