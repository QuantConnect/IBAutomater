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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import org.junit.jupiter.api.Test;

/**
 * Drives the login messages handler with a window built like the gateway's (v1050), never shown on screen
 */
public class LoginMessagesWindowTest {

    private static final String ACCOUNT_TASK_REQUIRED = "Login failed: a user account-task is required. Please download the IB Gateway"
        + " and follow the instructions provided https://www.interactivebrokers.com/en/trading/ibgateway-stable.php.";

    public static class Frame {
        private final String text;

        Frame(String text) {
            this.text = text;
        }

        public String text() {
            return this.text;
        }
    }

    public static class Browser {
        private final Frame frame;

        Browser(Frame frame) {
            this.frame = frame;
        }

        public Optional<Frame> mainFrame() {
            return Optional.ofNullable(this.frame);
        }
    }

    /**
     * Stands for JxBrowser's view, which the gateway shows the page in
     */
    public static class BrowserView extends JComponent {
        private final Browser browser;

        BrowserView(Browser browser) {
            this.browser = browser;
        }

        public Browser getBrowser() {
            return this.browser;
        }
    }

    private static JDialog createLoginMessagesDialog(Frame frame) {
        JDialog dialog = new JDialog();
        dialog.setTitle("Login Messages");
        JPanel panel = new JPanel();
        panel.add(new BrowserView(new Browser(frame)));
        dialog.setContentPane(panel);
        return dialog;
    }

    /**
     * Opens the window and returns the log line with the text of its page
     */
    private static String openLoginMessagesDialog(Frame frame) throws Exception {
        WindowEventListener listener = new WindowEventListener(new IBAutomater("user", "password", "paper", 4002, false, false));
        listener.eventDispatched(new WindowEvent(createLoginMessagesDialog(frame), WindowEvent.WINDOW_OPENED));

        // the login fails at once, the start doesn't wait for the page
        assertTrue(readLog().contains(ACCOUNT_TASK_REQUIRED));

        // the handler waits 15 seconds for the page to load
        for (int i = 0; i < 250; i++) {
            Optional<String> loginMessages = readLog().stream().filter(line -> line.startsWith("Login messages:")).findFirst();
            if (loginMessages.isPresent()) {
                return loginMessages.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("The login messages weren't logged");
    }

    private static List<String> readLog() throws Exception {
        return Files.readAllLines(Paths.get("IBAutomater.log"));
    }

    @Test
    public void LogsTheTextOfThePage() throws Exception {
        String loginMessages = openLoginMessagesDialog(new Frame("Account Management\n\nRequired to continue\n"
            + "Account Protection with Secure Login System\n  Complete\nResume Login"));

        assertEquals("Login messages: Account Management Required to continue Account Protection with Secure Login System"
            + " Complete Resume Login", loginMessages);
    }

    @Test
    public void LogsNoTextWhenThePageHasNoFrame() throws Exception {
        assertEquals("Login messages: ", openLoginMessagesDialog(null));
    }
}
