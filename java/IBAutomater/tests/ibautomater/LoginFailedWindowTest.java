/*
 * QUANTCONNECT.COM - Democratizing Finance, Empowering Individuals.
 * IBAutomater v1.0. Copyright 2019 QuantConnect Corporation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
*/

package ibautomater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextPane;
import org.junit.jupiter.api.Test;

/**
 * Drives the login failure handler with windows built like the gateway's dialogs, never shown on screen
 */
public class LoginFailedWindowTest {

    // IB's message for rejected credentials, as the gateway's resources hold it
    private static final String INVALID_CREDENTIALS = "Invalid username or password.<br><br>If you are in the process of opening an individual account,"
        + " please contact customer service to reset the password.";

    /**
     * A message dialog laid out like the gateway's: an icon, the message and its OK button
     */
    private static class MessageDialog extends JDialog {
        final AtomicInteger okClicks = new AtomicInteger();

        MessageDialog(String title, Component message) {
            this.setTitle(title);
            JButton ok = new JButton("OK");
            ok.addActionListener(e -> this.okClicks.incrementAndGet());

            JPanel panel = new JPanel();
            panel.add(new JLabel((String) null));
            panel.add(message);
            panel.add(ok);
            this.setContentPane(panel);
        }
    }

    private static WindowEventListener createListener() {
        return new WindowEventListener(new IBAutomater("user", "password", "paper", 4002, false, false));
    }

    private static JTextPane createTextPane(String text) {
        JTextPane textPane = new JTextPane();
        textPane.setContentType("text/html");
        textPane.setText("<html>" + text + "</html>");
        textPane.setEditable(false);
        return textPane;
    }

    private static boolean loggedLoginFailure(String line) throws Exception {
        return Files.readAllLines(Paths.get("IBAutomater.log")).stream().anyMatch(logged -> logged.startsWith(line));
    }

    @Test
    public void ReportsTheInvalidCredentialsDialogOfAnotherTitle() throws Exception {
        MessageDialog dialog = new MessageDialog("IBKR Gateway", createTextPane(INVALID_CREDENTIALS));

        // the whole chain of handlers, which reported it as an unknown message window
        createListener().eventDispatched(new WindowEvent(dialog, WindowEvent.WINDOW_OPENED));

        assertEquals(1, dialog.okClicks.get());
        assertTrue(loggedLoginFailure("Login failed, invalid credentials: Invalid username or password."));
    }

    @Test
    public void ReportsTheInvalidCredentialsMessageOfALabel() throws Exception {
        MessageDialog dialog = new MessageDialog("Error", new JLabel("<html>Support Code: 1201<br>" + INVALID_CREDENTIALS + "</html>"));

        assertTrue(createListener().HandleLoginFailedWindow(dialog, WindowEvent.WINDOW_OPENED));

        assertEquals(1, dialog.okClicks.get());
        assertTrue(loggedLoginFailure("Login failed, invalid credentials: Support Code: 1201 Invalid username or password."));
    }

    @Test
    public void ReportsTheLoginFailedDialogAsBefore() throws Exception {
        MessageDialog dialog = new MessageDialog("Login failed", createTextPane("Support Code: 1202<br>" + INVALID_CREDENTIALS));

        assertTrue(createListener().HandleLoginFailedWindow(dialog, WindowEvent.WINDOW_OPENED));

        assertEquals(1, dialog.okClicks.get());
        assertTrue(loggedLoginFailure("Login failed: Support Code: 1202 Invalid username or password."));
    }

    @Test
    public void IgnoresOtherMessagesOfDialogs() throws Exception {
        MessageDialog dialog = new MessageDialog("IBKR Gateway",
            createTextPane("Connection to server failed: Server disconnected, please try again"));

        assertFalse(createListener().HandleLoginFailedWindow(dialog, WindowEvent.WINDOW_OPENED));

        assertEquals(0, dialog.okClicks.get());
    }

    @Test
    public void IgnoresTheMessageInOtherWindows() throws Exception {
        JFrame frame = new JFrame("IBKR Gateway");
        frame.setContentPane(new JPanel());
        frame.getContentPane().add(new JLabel("Invalid username or password."));

        assertFalse(createListener().HandleLoginFailedWindow(frame, WindowEvent.WINDOW_OPENED));
    }

    @Test
    public void IgnoresTheDialogClosing() throws Exception {
        MessageDialog dialog = new MessageDialog("IBKR Gateway", createTextPane(INVALID_CREDENTIALS));

        assertFalse(createListener().HandleLoginFailedWindow(dialog, WindowEvent.WINDOW_CLOSED));

        assertEquals(0, dialog.okClicks.get());
    }
}
