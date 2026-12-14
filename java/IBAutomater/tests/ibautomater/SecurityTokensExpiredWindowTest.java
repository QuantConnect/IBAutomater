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

import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/**
 * Drives the handler of the security tokens expired window with windows built like the gateway's, never shown on screen
 */
public class SecurityTokensExpiredWindowTest {

    private static final String SECURITY_TOKENS_EXPIRED = "Connection to server failed: The security tokens associated with your login"
        + " credentials have expired (routinely) in accordance with our security protocols. Please manually enter your username and"
        + " password to access IB Gateway.";

    /**
     * A message dialog of the gateway: the message and its OK button
     */
    private static class MessageDialog extends JDialog {
        final AtomicInteger okClicks = new AtomicInteger();

        MessageDialog(String message) {
            this.setTitle("IBKR Gateway");
            this.setName("dialog1");

            JTextPane textPane = new JTextPane();
            textPane.setContentType("text/html");
            textPane.setText("<html><body>" + message + " <a href=\"https://www.ibkrguides.com/traderworkstation/auto-restart-considerations.htm\">"
                + "Auto Restart Information</a></body></html>");
            JButton okButton = new JButton("OK");
            okButton.addActionListener(e -> this.okClicks.incrementAndGet());

            JPanel panel = new JPanel();
            panel.add(textPane);
            panel.add(okButton);
            this.setContentPane(panel);
        }
    }

    /**
     * The main window, which counts the requests to close it
     */
    private static class MainFrame extends JFrame {
        final CountDownLatch closing = new CountDownLatch(1);

        MainFrame() {
            super("IBKR Gateway");
            this.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    closing.countDown();
                }
            });
        }
    }

    @Test
    public void ClosesTheGatewayAtTheSecurityTokensExpiredWindow() throws Exception {
        IBAutomater automater = new IBAutomater("user", "password", "live", 4001, false, false);
        MainFrame mainFrame = new MainFrame();
        automater.setMainWindow(mainFrame);
        WindowEventListener listener = new WindowEventListener(automater);
        MessageDialog dialog = new MessageDialog(SECURITY_TOKENS_EXPIRED);
        // the listeners of the other tests' automaters log the main window's close to the same file, each at its own position:
        // the event thread holds the close until the log is read
        CountDownLatch logRead = new CountDownLatch(1);
        SwingUtilities.invokeLater(() -> {
            try {
                logRead.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException exception) {
            }
        });

        listener.eventDispatched(new WindowEvent(dialog, WindowEvent.WINDOW_OPENED));

        List<String> log = Files.readAllLines(Paths.get("IBAutomater.log"));
        logRead.countDown();
        assertTrue(log.contains(SECURITY_TOKENS_EXPIRED + " Auto Restart Information"));
        assertTrue(log.contains("Security tokens expired, closing IBGateway."));
        assertTrue(log.stream().noneMatch(line -> line.startsWith("Unknown message window detected")));
        assertEquals(1, dialog.okClicks.get());
        assertTrue(mainFrame.closing.await(10, TimeUnit.SECONDS), "the main window wasn't closed");
    }

    @Test
    public void IgnoresOtherConnectionFailures() {
        WindowEventListener listener = new WindowEventListener(new IBAutomater("user", "password", "live", 4001, false, false));
        MessageDialog dialog = new MessageDialog("Connection to server failed: Server disconnected, please try again");

        assertFalse(listener.HandleSecurityTokensExpiredWindow(dialog, WindowEvent.WINDOW_OPENED));
        assertEquals(0, dialog.okClicks.get());
    }

    @Test
    public void IgnoresOtherWindowEvents() {
        WindowEventListener listener = new WindowEventListener(new IBAutomater("user", "password", "live", 4001, false, false));
        MessageDialog dialog = new MessageDialog(SECURITY_TOKENS_EXPIRED);

        assertFalse(listener.HandleSecurityTokensExpiredWindow(dialog, WindowEvent.WINDOW_CLOSED));
        assertEquals(0, dialog.okClicks.get());
    }
}
