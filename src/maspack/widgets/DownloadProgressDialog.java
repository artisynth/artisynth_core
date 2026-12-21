/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.widgets;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

import maspack.fileutil.FileTransferEvent;
import maspack.fileutil.FileTransferListener;

/**
 * Dialog that shows the progress of a file download, with a Cancel button.
 * It is a {@link FileTransferListener}, so it can be added directly to a
 * {@code FileManager}. Listener methods may be called from any thread, and
 * all other methods may also be called from any thread; the dialog's
 * components are only updated on the event dispatch thread.
 *
 * <p>The dialog does not cancel anything itself: pressing Cancel, or closing
 * the dialog's window, runs the action set by {@link #setCancelAction},
 * which should arrange for the download to stop (e.g., by interrupting the
 * downloading thread or calling {@code FileManager.setCancelRequested}).
 * The dialog stays open, showing "Cancelling ...", until it is disposed by
 * its owner, normally when the download has stopped.
 */
public class DownloadProgressDialog extends JDialog
   implements FileTransferListener {

   private static final long serialVersionUID = 1L;

   private static final String[] UNITS = {"B", "KB", "MB", "GB"};

   private JLabel myMessageLabel;
   private JProgressBar myProgressBar;
   private JLabel myDetailLabel;
   private JButton myCancelButton;
   private volatile Runnable myCancelAction;
   private volatile boolean myCancelPressed = false;
   private long myStartTime = 0;

   /**
    * Creates a new download progress dialog. The dialog is not made
    * visible.
    *
    * @param owner owner of the dialog, or {@code null}
    * @param title dialog title
    * @param message message describing what is being downloaded
    * @param modal if {@code true}, the dialog is modal
    */
   public DownloadProgressDialog (
      Window owner, String title, String message, boolean modal) {

      super (owner, title,
             modal ? ModalityType.APPLICATION_MODAL : ModalityType.MODELESS);

      myMessageLabel = new JLabel (message);
      myProgressBar = new JProgressBar (0, 1000);
      myProgressBar.setIndeterminate (true);
      myProgressBar.setStringPainted (false);
      myDetailLabel = new JLabel ("Connecting ...");

      myCancelButton = new JButton ("Cancel");
      myCancelButton.addActionListener (e -> cancel());

      JPanel center = new JPanel();
      center.setLayout (new BoxLayout (center, BoxLayout.Y_AXIS));
      center.setBorder (BorderFactory.createEmptyBorder (12, 12, 4, 12));
      myMessageLabel.setAlignmentX (Component.LEFT_ALIGNMENT);
      myProgressBar.setAlignmentX (Component.LEFT_ALIGNMENT);
      myDetailLabel.setAlignmentX (Component.LEFT_ALIGNMENT);
      center.add (myMessageLabel);
      center.add (Box.createRigidArea (new Dimension (0, 8)));
      center.add (myProgressBar);
      center.add (Box.createRigidArea (new Dimension (0, 4)));
      center.add (myDetailLabel);

      JPanel buttons = new JPanel (new FlowLayout (FlowLayout.CENTER));
      buttons.add (myCancelButton);

      getContentPane().add (center, BorderLayout.CENTER);
      getContentPane().add (buttons, BorderLayout.SOUTH);

      // closing the window is the same as pressing Cancel
      setDefaultCloseOperation (WindowConstants.DO_NOTHING_ON_CLOSE);
      addWindowListener (new WindowAdapter() {
         @Override
         public void windowClosing (WindowEvent e) {
            cancel();
         }
      });
      pack();
      Dimension size = getSize();
      setSize (Math.max (size.width, 420), size.height);
      setResizable (false);
      if (owner != null) {
         GuiUtils.locateCenter (this, owner);
      }
      else {
         setLocationRelativeTo (null);
      }
   }

   /**
    * Sets the action run (on the event dispatch thread) when Cancel is
    * pressed or the dialog's window is closed.
    *
    * @param action cancel action, or {@code null}
    */
   public void setCancelAction (Runnable action) {
      myCancelAction = action;
   }

   /**
    * Returns {@code true} if Cancel has been pressed or the dialog's window
    * has been closed.
    *
    * @return {@code true} if cancellation was requested
    */
   public boolean isCancelPressed() {
      return myCancelPressed;
   }

   /**
    * Sets the message describing what is being downloaded.
    *
    * @param message new message
    */
   public void setMessage (String message) {
      onEventThread (() -> myMessageLabel.setText (message));
   }

   private void cancel() {
      if (!myCancelPressed) {
         myCancelPressed = true;
         myCancelButton.setEnabled (false);
         myDetailLabel.setText ("Cancelling ...");
         Runnable action = myCancelAction;
         if (action != null) {
            action.run();
         }
      }
   }

   private void onEventThread (Runnable r) {
      if (SwingUtilities.isEventDispatchThread()) {
         r.run();
      }
      else {
         SwingUtilities.invokeLater (r);
      }
   }

   /**
    * Formats a byte count using B, KB, MB or GB.
    */
   static String formatSize (double bytes) {
      int idx = 0;
      while (bytes >= 1000 && idx < UNITS.length-1) {
         bytes /= 1024;
         idx++;
      }
      return (idx == 0 ?
              String.format ("%d %s", (long)bytes, UNITS[idx]) :
              String.format ("%.1f %s", bytes, UNITS[idx]));
   }

   /**
    * Creates the progress detail text for an event: the amount downloaded
    * and, if known, the total size, followed by the transfer rate.
    */
   String detailText (FileTransferEvent event) {
      long done = event.getDestinationSize();
      long total = event.getSourceSize();
      StringBuilder sb = new StringBuilder();
      sb.append (formatSize (done));
      if (total > 0) {
         sb.append (" of " + formatSize (total));
      }
      double secs = (event.getEventTime() - myStartTime)/1000.0;
      if (secs > 0.5) {
         sb.append ("  (" + formatSize (done/secs) + "/s)");
      }
      return sb.toString();
   }

   private void update (FileTransferEvent event) {
      if (myCancelPressed) {
         return;
      }
      double p = event.getProgress();
      String detail = detailText (event);
      onEventThread (() -> {
         if (myCancelPressed) {
            return;
         }
         if (p >= 0) {
            myProgressBar.setIndeterminate (false);
            myProgressBar.setValue ((int)Math.round (1000*Math.min (p, 1.0)));
         }
         myDetailLabel.setText (detail);
      });
   }

   /**
    * {@inheritDoc}
    */
   public void transferStarted (FileTransferEvent event) {
      myStartTime = event.getEventTime();
      update (event);
   }

   /**
    * {@inheritDoc}
    */
   public void transferUpdated (FileTransferEvent event) {
      update (event);
   }

   /**
    * {@inheritDoc}
    */
   public void transferCompleted (FileTransferEvent event) {
      update (event);
   }
}
