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
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Drives the login messages handler with a window built like the gateway's (v1050), never shown on screen
 */
public class LoginMessagesWindowTest {

    private static final String ACCOUNT_TASK_REQUIRED = "Login failed: a user account-task is required. Please download the IB Gateway"
        + " and follow the instructions provided https://www.interactivebrokers.com/en/trading/ibgateway-stable.php.";

    /**
     * Stands for the page, which shows its loading text until it renders its text, the given time after the window opens
     */
    public static class Page {
        private final String loadingText;
        private final String text;
        private final long renderTime;

        Page(String text, long renderMillis) {
            this("", text, renderMillis);
        }

        Page(String loadingText, String text, long renderMillis) {
            this.loadingText = loadingText;
            this.text = text;
            this.renderTime = System.currentTimeMillis() + renderMillis;
        }

        String text() {
            return System.currentTimeMillis() < this.renderTime ? this.loadingText : this.text;
        }
    }

    public static class Frame {
        private final Page page;

        Frame(Page page) {
            this.page = page;
        }

        public String text() {
            return this.page.text();
        }
    }

    /**
     * Stands for a frame whose renderer never answers
     */
    public static class StalledFrame extends Frame {
        volatile Boolean readOnDaemonThread;

        StalledFrame() {
            super(null);
        }

        @Override
        public String text() {
            this.readOnDaemonThread = Thread.currentThread().isDaemon();
            while (true) {
                try {
                    Thread.sleep(Long.MAX_VALUE);
                }
                catch (InterruptedException exception) {
                }
            }
        }
    }

    /**
     * Stands for a frame whose renderer answers the reads made in the given time after the window opens late, by the given delay
     */
    public static class SlowFrame extends Frame {
        private final long slowFrom;
        private final long slowUntil;
        private final long delayMillis;

        SlowFrame(Page page, long slowFromMillis, long slowUntilMillis, long delayMillis) {
            super(page);
            this.slowFrom = System.currentTimeMillis() + slowFromMillis;
            this.slowUntil = System.currentTimeMillis() + slowUntilMillis;
            this.delayMillis = delayMillis;
        }

        @Override
        public String text() {
            long now = System.currentTimeMillis();
            if (now >= this.slowFrom && now < this.slowUntil) {
                try {
                    Thread.sleep(this.delayMillis);
                }
                catch (InterruptedException exception) {
                }
            }
            return super.text();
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

    public static class WebEngine {
        private final Frame frame;

        WebEngine(Page page) {
            this(new Frame(page));
        }

        WebEngine(Frame frame) {
            this.frame = frame;
        }

        public Object executeScript(String script) {
            // like JavaFX's
            if (!Platform.isFxApplicationThread()) {
                throw new IllegalStateException("Not on FX application thread");
            }
            return this.frame.text();
        }
    }

    public static class WebView {
        private final WebEngine engine;

        WebView(WebEngine engine) {
            this.engine = engine;
        }

        public WebEngine getEngine() {
            return this.engine;
        }

        public Object lookup(String selector) {
            return selector.equals(".web-view") ? this : null;
        }
    }

    public static class Scene {
        private final WebView root;

        Scene(WebView root) {
            this.root = root;
        }

        public WebView getRoot() {
            return this.root;
        }
    }

    /**
     * Stands for the gateway's (v1050) package-private subclasses
     */
    private static class GatewayPanel extends JFXPanel {
    }

    private static class GatewayWebView extends WebView {
        GatewayWebView(WebEngine engine) {
            super(engine);
        }
    }

    private static JFXPanel javaFxPanel(JFXPanel panel, WebView webView) {
        panel.setScene(new Scene(webView));
        return panel;
    }

    /**
     * The login messages window, which counts the requests to close it
     */
    private static class LoginMessagesDialog extends JDialog {
        final CountDownLatch closing = new CountDownLatch(1);

        LoginMessagesDialog(JComponent view) {
            this.setTitle("Login Messages");
            JPanel panel = new JPanel();
            panel.add(view);
            this.setContentPane(panel);
            this.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    closing.countDown();
                }
            });
        }
    }

    // the log by the time the text of the page is logged, before the window's close
    private static List<String> log;

    /**
     * Opens a login messages window showing the given view, whose page asks for a required account task,
     * and returns the log line with the text of its page
     */
    private static String openLoginMessagesDialog(JComponent view) throws Exception {
        return openLoginMessagesDialog(view, true);
    }

    /**
     * Opens a login messages window showing the given view and returns the log line with the text of its page
     */
    private static String openLoginMessagesDialog(JComponent view, boolean accountTaskRequired) throws Exception {
        LoginMessagesDialog dialog = new LoginMessagesDialog(view);
        // the listeners of the other tests' automaters log the window's close to the same file, each at its own position:
        // the event thread holds the close until the log is read
        CountDownLatch logRead = new CountDownLatch(1);
        SwingUtilities.invokeLater(() -> {
            try {
                logRead.await(40, TimeUnit.SECONDS);
            }
            catch (InterruptedException exception) {
            }
        });

        WindowEventListener listener = new WindowEventListener(new IBAutomater("user", "password", "paper", 4002, false, false));
        listener.eventDispatched(new WindowEvent(dialog, WindowEvent.WINDOW_OPENED));

        // the login doesn't fail before the page is read
        assertFalse(readLog().contains(ACCOUNT_TASK_REQUIRED));

        // the handler reads the page from 15 seconds after the window opens, until 25 seconds after it
        Optional<String> loginMessages = Optional.empty();
        for (int i = 0; i < 400 && !loginMessages.isPresent(); i++) {
            Thread.sleep(100);
            loginMessages = readLog().stream().filter(line -> line.startsWith("Login messages:")).findFirst();
        }
        log = readLog();
        logRead.countDown();

        assertTrue(loginMessages.isPresent(), "The login messages weren't logged");
        // only a required account task fails the login, any other page is closed for the login to go on
        assertEquals(accountTaskRequired, log.contains(ACCOUNT_TASK_REQUIRED));
        assertEquals(!accountTaskRequired, dialog.closing.await(accountTaskRequired ? 500 : 10000, TimeUnit.MILLISECONDS));
        return loginMessages.get();
    }

    private static BrowserView browserView(Page page) {
        return new BrowserView(new Browser(new Frame(page)));
    }

    private static List<String> readLog() throws Exception {
        return Files.readAllLines(Paths.get("IBAutomater.log"));
    }

    private static final String PAGE_TEXT = "Account Management\n\nRequired to continue\n"
        + "Account Protection with Secure Login System\n  Complete\nResume Login";
    private static final String LOGGED_TEXT = "Login messages: Account Management Required to continue Account Protection with Secure Login System"
        + " Complete Resume Login";

    @Test
    public void LogsTheTextOfThePage() throws Exception {
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(browserView(new Page(PAGE_TEXT, 0))));
    }

    @Test
    public void LogsTheTextOfAPageRenderedAfterTheFirstRead() throws Exception {
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(browserView(new Page(PAGE_TEXT, 17000))));
    }

    @Test
    public void LogsTheTextOfAPageRenderedAfterItsLoadingText() throws Exception {
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(browserView(new Page("Loading…", PAGE_TEXT, 17000))));
    }

    @Test
    public void LogsNoTextWhenThePageStalls() throws Exception {
        StalledFrame frame = new StalledFrame();
        assertEquals("Login messages: ", openLoginMessagesDialog(new BrowserView(new Browser(frame)), false));
        // the stalled read can't keep the gateway alive
        assertTrue(frame.readOnDaemonThread);
        assertTrue(log.stream().anyMatch(line -> line.startsWith("Error: java.util.concurrent.TimeoutException")));
    }

    @Test
    public void LogsTheTextOfAPageWhoseFirstReadIsSlow() throws Exception {
        // the first read, 15 seconds after the window opens, answers 6.2 seconds later
        SlowFrame frame = new SlowFrame(new Page(PAGE_TEXT, 0), 0, 16000, 6200);
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(new BrowserView(new Browser(frame))));
    }

    @Test
    public void LogsTheTextByTheDeadlineWhenALateReadIsSlow() throws Exception {
        // the reads from 23 seconds after the window opens answer 10 seconds later
        SlowFrame frame = new SlowFrame(new Page(PAGE_TEXT, 0), 23000, 60000, 10000);
        long openTime = System.currentTimeMillis();
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(new BrowserView(new Browser(frame))));
        // the start waits for the line until 30 seconds after the window opens, reading the log every second
        long loggedMillis = System.currentTimeMillis() - openTime;
        assertTrue(loggedMillis < 26500, "logged " + loggedMillis + " ms after the window opened");
        assertTrue(log.stream().noneMatch(line -> line.startsWith("Error:")));
    }

    @Test
    public void LogsTheTextOfTheJavaFxPage() throws Exception {
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(javaFxPanel(new JFXPanel(), new WebView(new WebEngine(new Page(PAGE_TEXT, 0))))));
    }

    @Test
    public void LogsTheTextOfTheJavaFxPageOfTheGatewaysPanel() throws Exception {
        // the panel and the web view are package-private subclasses
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(javaFxPanel(new GatewayPanel(), new GatewayWebView(new WebEngine(new Page(PAGE_TEXT, 0))))));
    }

    @Test
    public void LogsTheTextOfAJavaFxPageWhoseReadsAreSlow() throws Exception {
        // every read answers 6.2 seconds later: the first one, 15 seconds after the window opens, answers before the deadline
        SlowFrame frame = new SlowFrame(new Page(PAGE_TEXT, 0), 0, 60000, 6200);
        assertEquals(LOGGED_TEXT, openLoginMessagesDialog(javaFxPanel(new JFXPanel(), new WebView(new WebEngine(frame)))));
    }

    @Test
    public void LogsNoTextWhenThePageHasNoFrame() throws Exception {
        assertEquals("Login messages: ", openLoginMessagesDialog(new BrowserView(new Browser(null)), false));
    }

    @Test
    public void FailsTheLoginOfAPageAskingForAVerification() throws Exception {
        String pageText = "Verification Needed Please perform the following steps to validate your identity Verify your email"
            + " Enter Verification Token you received in your email address Submit";
        assertEquals("Login messages: " + pageText, openLoginMessagesDialog(browserView(new Page(pageText, 0))));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // the Client Portal login page, shown to paper accounts
        "Live Paper Live trading mode selected Login Problem with logging in? Client Portal is now mobile-optimized",
        "Welcome, User Thank You Resume Login © 2026 Interactive Brokers LLC",
        // a task that can be completed later
        "Welcome, User Account Management Annual Account Information Update Complete Later Resume Login © 2026 Interactive Brokers LLC"
    })
    public void ClosesTheWindowOfAPageWithNoRequiredAccountTask(String pageText) throws Exception {
        assertEquals("Login messages: " + pageText, openLoginMessagesDialog(browserView(new Page(pageText, 0)), false));
    }

    private static final String CONFIGURATION_UPDATED = "Configuration settings updated.";

    private static WindowEventListener createListener() throws Exception {
        // the configuration line of an earlier test can still be logged, to the same file
        Thread.sleep(3000);
        return new WindowEventListener(new IBAutomater("user", "password", "paper", 4002, false, false));
    }

    @Test
    public void LogsTheConfigurationLineOnceNoLoginMessagesWindowOpened() throws Exception {
        WindowEventListener listener = createListener();

        assertTrue(listener.HandleConfigurationWindow(new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED));

        // the window can open right after the configuration, so its line waits for it
        Thread.sleep(1000);
        assertFalse(readLog().contains(CONFIGURATION_UPDATED));
        Thread.sleep(3000);
        assertTrue(readLog().contains(CONFIGURATION_UPDATED));
    }

    // the window opens before the configuration completes or right after it
    @ParameterizedTest
    @CsvSource({ "true, true", "true, false", "false, true", "false, false" })
    public void HoldsTheConfigurationLineUntilThePageIsRead(boolean windowOpensFirst, boolean accountTaskRequired) throws Exception {
        WindowEventListener listener = createListener();
        String pageText = accountTaskRequired ? PAGE_TEXT : "Welcome, User Thank You Resume Login";
        LoginMessagesDialog dialog = new LoginMessagesDialog(browserView(new Page(pageText, 0)));
        ConfigurationWindowTest.ConfigurationFrame configuration = new ConfigurationWindowTest.ConfigurationFrame(null, false);

        if (windowOpensFirst) {
            listener.eventDispatched(new WindowEvent(dialog, WindowEvent.WINDOW_OPENED));
            assertTrue(listener.HandleConfigurationWindow(configuration, WindowEvent.WINDOW_OPENED));
        }
        else {
            assertTrue(listener.HandleConfigurationWindow(configuration, WindowEvent.WINDOW_OPENED));
            Thread.sleep(500);
            listener.eventDispatched(new WindowEvent(dialog, WindowEvent.WINDOW_OPENED));
        }
        // the other tests' listeners log the window's close to the same file: the event thread holds it until the log is read
        CountDownLatch logRead = new CountDownLatch(1);
        SwingUtilities.invokeLater(() -> {
            try {
                logRead.await(60, TimeUnit.SECONDS);
            }
            catch (InterruptedException exception) {
            }
        });

        List<String> lines;
        try {
            // the page is read from 15 seconds after the window opens
            Thread.sleep(5000);
            assertFalse(readLog().contains(CONFIGURATION_UPDATED));
            for (int i = 0; i < 400 && readLog().stream().noneMatch(line -> line.startsWith("Login messages:")); i++) {
                Thread.sleep(100);
            }
            Thread.sleep(2000);
            lines = readLog();
        }
        finally {
            logRead.countDown();
        }

        // the start is told the login completed only when the page asks for nothing, and after its text
        assertEquals(accountTaskRequired, lines.contains(ACCOUNT_TASK_REQUIRED));
        assertEquals(!accountTaskRequired, lines.contains(CONFIGURATION_UPDATED));
        if (!accountTaskRequired) {
            assertEquals(lines.indexOf("Login messages: " + pageText) + 2, lines.indexOf(CONFIGURATION_UPDATED));
        }
    }
}
