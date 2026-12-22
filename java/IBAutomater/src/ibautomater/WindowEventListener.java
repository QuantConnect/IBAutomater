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

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.WindowEvent;
import java.io.File;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JRadioButton;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JToggleButton;
import javax.swing.JTree;
import javax.swing.ListModel;
import javax.swing.SwingUtilities;
import javax.swing.tree.TreePath;

/**
 * The event listener implementation handles the detection and handling of known and supported IBGateway windows.
 *
 * @author QuantConnect Corporation
 */
public class WindowEventListener implements AWTEventListener {
    private final IBAutomater automater;
    private final HashMap<Integer, String> handledEvents = new HashMap<Integer, String>(){
        {
            this.put(WindowEvent.WINDOW_OPENED, "WINDOW_OPENED");
            this.put(WindowEvent.WINDOW_ACTIVATED, "WINDOW_ACTIVATED");
            this.put(WindowEvent.WINDOW_DEACTIVATED, "WINDOW_DEACTIVATED");
            this.put(WindowEvent.WINDOW_CLOSING, "WINDOW_CLOSING");
            this.put(WindowEvent.WINDOW_CLOSED, "WINDOW_CLOSED");
        }
    };
    private boolean isAutoRestartTokenExpired = false;
    private boolean restartNow = false;
    private Window viewLogsWindow = null;

    private int twoFactorConfirmationAttempts = 0;
    private final int maxTwoFactorConfirmationAttempts = 3;
    // until the first login completes, a 2FA window closing is no proof of a confirmation
    private boolean loginCompleted = false;
    private boolean twoFactorMaximumAttemptsReported = false;
    // the gateway closed the 2FA window of the start, unconfirmed, and no other window opened since
    private boolean twoFactorWindowClosedByGateway = false;
    private volatile boolean loginRetryPending = false;
    private final long loginMessagesLoadMillis = 15000;
    private final long loginMessagesTimeoutMillis = 25000;
    // multiplied by the 2FA attempts made: IB takes a failed 2FA as a failed login attempt
    long twoFactorRetryDelayMillis = 10000;
    // the login messages window can open right after the configuration
    private final long loginMessagesOpenMillis = 2000;
    private final Object loginMessagesLock = new Object();
    // the login messages windows whose page isn't read yet
    private int loginMessagesPending = 0;
    private boolean accountTaskRequired = false;
    
    private ScheduledFuture<?> twoFATimeoutFuture;

    /**
     * Creates a new instance of the {@link WindowEventListener} class.
     *
     * @param automater The {@link IBAutomater} instance
     */
    WindowEventListener(IBAutomater automater) {
        this.automater = automater;
    }

    /**
     * Invoked when an event is dispatched in the AWT.
     *
     * @param awtEvent The event to be processed
     */
    @Override
    public void eventDispatched(AWTEvent awtEvent) {
        int eventId = awtEvent.getID();
        Window window = ((WindowEvent)awtEvent).getWindow();

        if (this.handledEvents.containsKey(eventId)) {
            this.automater.logMessage("Window event: [" + this.handledEvents.get(eventId) + "] - Window title: [" + Common.getTitle(window) + "] - Window name: [" + window.getName() + "]");
        }
        else {
            return;
        }

        if (eventId == WindowEvent.WINDOW_OPENED) {
            // the login moved on
            this.twoFactorWindowClosedByGateway = false;
        }

        try {
            if (this.HandleLoginWindow(window, eventId)) {
                return;
            }
            if (this.HandleLoginWindowShownAgain(window, eventId)) {
                return;
            }
            if (this.HandleLoginFailedWindow(window, eventId)) {
                return;
            }
            if (this.HandleServerDisconnectedWindow(window, eventId)) {
                return;
            }
            if (this.HandleSecurityTokensExpiredWindow(window, eventId)) {
                return;
            }
            if (this.HandleTooManyFailedLoginAttemptsWindow(window, eventId)) {
                return;
            }
            if (this.HandlePasswordNoticeWindow(window, eventId)) {
                return;
            }
            if (this.HandleInitializationWindow(window, eventId)) {
                return;
            }
            if (this.HandlePaperTradingAccountWindow(window, eventId)) {
                return;
            }
            if (this.HandleUnsupportedVersionWindow(window, eventId)) {
                return;
            }
            if (this.HandleConfigurationWindow(window, eventId)) {
                return;
            }
            if (this.HandleExistingSessionDetectedWindow(window, eventId)) {
                return;
            }
            if (this.HandleReloginRequiredWindow(window, eventId)) {
                return;
            }
            if (this.HandleFinancialAdvisorWarningWindow(window, eventId)) {
                return;
            }
            if (this.HandleExitSessionSettingWindow(window, eventId)) {
                return;
            }
            if (this.HandleApiNotAvailableWindow(window, eventId)) {
                return;
            }
            if (this.HandleEnableAutoRestartConfirmationWindow(window, eventId)) {
                return;
            }
            if (this.HandleAutoRestartTokenExpiredWindow(window, eventId)) {
                return;
            }
            if (this.HandleViewLogsWindow(window, eventId)) {
                return;
            }
            if (this.HandleExportFileNameWindow(window, eventId)) {
                return;
            }
            if (this.HandleExportFinishedWindow(window, eventId)) {
                return;
            }
            if (this.HandleAutoRestartNowWindow(window, eventId)) {
                return;
            }
            if (this.HandleTwoFactorAuthenticationWindow(window, eventId)) {
                return;
            }
            if (this.HandleDisplayMarketDataWindow(window, eventId)) {
                return;
            }
            if (this.HandleUseSslEncryptionWindow(window, eventId)) {
                return;
            }
            if (this.HandleOrderConfirmationWindow(window, eventId)) {
                return;
            }
            if (this.HandleLoginMessages(window, eventId)) {
                return;
            }

            HandleUnknownMessageWindow(window, eventId);
        }
        catch (Exception e) {
            this.automater.logError(e);
        }
    }

    /**
     * Detects and handles the login messages window.
     * - logs the text of the window's web page
     * - fails the login if the page asks for a required account task, closes the window otherwise
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleLoginMessages(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title == null || !title.equals("Login Messages")) {
            return false;
        }

        synchronized (this.loginMessagesLock) {
            this.loginMessagesPending++;
        }

        // the window holds a web page, loaded after it opens, which tells the task IB asks for, if any
        new Thread(() -> {
            long deadline = System.currentTimeMillis() + this.loginMessagesTimeoutMillis;
            String text = "";
            Exception error = null;
            try {
                Thread.sleep(this.loginMessagesLoadMillis);
                // the page can render its text later still, after a loading text: the text it shows by the deadline is logged
                while (true) {
                    // JxBrowser's read can wait for its renderer with no timeout, so it runs on a thread that can't keep the gateway alive
                    FutureTask<String> read = new FutureTask<>(() -> this.getLoginMessages(window));
                    Thread reader = new Thread(read);
                    reader.setDaemon(true);
                    reader.start();
                    try {
                        // a slow read can still answer before the deadline, and a read can't delay the line past it
                        String pageText = read.get(Math.max(deadline - System.currentTimeMillis(), 0), TimeUnit.MILLISECONDS);
                        if (!pageText.isEmpty()) {
                            text = pageText;
                        }
                        error = null;
                    }
                    catch (ExecutionException exception) {
                        error = exception;
                    }
                    catch (TimeoutException exception) {
                        // the page didn't answer by the deadline: the text of an earlier read is logged
                        if (text.isEmpty()) {
                            error = exception;
                        }
                        break;
                    }
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) {
                        break;
                    }
                    Thread.sleep(Math.min(remaining, 1000));
                }
            }
            catch (InterruptedException exception) {
            }
            if (error != null) {
                this.automater.logError(error);
            }
            // IB's labels of what blocks the login, a required task or an identity verification:
            // any other page is closed, and the login tells if it can go on
            String lowerCaseText = text.toLowerCase();
            boolean accountTaskRequired = lowerCaseText.contains("required to continue") || lowerCaseText.contains("verification needed");
            if (accountTaskRequired) {
                this.automater.logMessage("Login failed: a user account-task is required. Please download"
                        + " the IB Gateway and follow the instructions provided https://www.interactivebrokers.com/en/trading/ibgateway-stable.php.");
            }
            this.automater.logMessage("Login messages: " + text);
            if (!accountTaskRequired) {
                this.automater.logMessage("No required account task found, closing the login messages window");
            }
            synchronized (this.loginMessagesLock) {
                this.loginMessagesPending--;
                this.accountTaskRequired |= accountTaskRequired;
                this.loginMessagesLock.notifyAll();
            }
            if (!accountTaskRequired) {
                Toolkit.getDefaultToolkit().getSystemEventQueue().postEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
            }
        }).start();
        return true;
    }

    /**
     * Gets the text of the web page of the login messages window.
     *
     * @param window The window instance
     *
     * @return Returns the text of the page, empty if it has none yet
     */
    private String getLoginMessages(Window window) throws Exception {
        for (Component component : Common.getComponents(window)) {
            // the gateway brings JxBrowser and JavaFX, which IBAutomater isn't built against
            if (component.getClass().getSimpleName().equals("BrowserView")) {
                Object browser = invoke(component, "getBrowser");
                Optional<?> mainFrame = (Optional<?>) invoke(browser, "mainFrame");
                if (mainFrame.isPresent()) {
                    return ((String) invoke(mainFrame.get(), "text")).replaceAll("\\s+", " ").trim();
                }
            }
            else if (extendsClass(component, "javafx.embed.swing.JFXPanel")) {
                // the gateway's web view when JxBrowser isn't allowed, a subclass of JFXPanel, read on the JavaFX thread
                FutureTask<Object> read = new FutureTask<>(() -> {
                    Object scene = invoke(component, "getScene");
                    Object root = scene == null ? null : invoke(scene, "getRoot");
                    Object webView = root == null ? null : invoke(root, "lookup", ".web-view");
                    if (webView == null) {
                        return null;
                    }
                    return invoke(invoke(webView, "getEngine"), "executeScript", "document.body ? document.body.innerText : ''");
                });
                Class.forName("javafx.application.Platform").getMethod("runLater", Runnable.class).invoke(null, read);
                // the caller's wait, on the deadline, bounds this one
                Object text = read.get();
                if (text instanceof String) {
                    return ((String) text).replaceAll("\\s+", " ").trim();
                }
            }
        }
        return "";
    }

    /**
     * Tells whether an object is an instance of the named class, which IBAutomater can't load itself
     */
    private static boolean extendsClass(Object object, String className) {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals(className)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Calls a public method of an object, taking no argument or a string
     */
    private static Object invoke(Object object, String name, String... arguments) throws Exception {
        // the gateway's classes, such as its JFXPanel, can be package-private: their methods are called through their public base class
        Class<?> type = object.getClass();
        while (!Modifier.isPublic(type.getModifiers())) {
            type = type.getSuperclass();
        }
        Class<?>[] types = new Class<?>[arguments.length];
        Arrays.fill(types, String.class);
        return type.getMethod(name, types).invoke(object, (Object[]) arguments);
    }

    /**
     * Detects and handles the main login window.
     * - selects the "IB API" toggle button
     * - selects the "Live Trading" or "Paper Trading" toggle button
     * - enters the IB user name and password
     * - selects the "Use SSL" check box
     * - clicks the "Log In" or "Paper Log In" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    boolean HandleLoginWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED || 
            // restarting, no need to manually log in
            this.automater.getSettings().getRestarting()) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title == null ||
            !Common.isFrame(window) ||
            (
            // v1023
            !title.equals("IBKR Gateway") &&
            !title.equals("IB Gateway") &&
             // v981
             !title.equals("Interactive Brokers Gateway"))) {
            return false;
        }

        String buttonIbApiText = "IB API";
        JToggleButton ibApiButton = Common.getToggleButton(window, buttonIbApiText);

        // v1050 opens the window that follows the login with the login window's title
        if (ibApiButton == null && Common.getButton(window, "Log In") == null && Common.getButton(window, "Paper Log In") == null) {
            return false;
        }

        this.automater.setMainWindow(window);
        this.automater.logMessage("Main window - Window title: [" + title + "] - Window name: [" + window.getName() + "]");

        boolean isLiveTradingMode = this.automater.getSettings().getTradingMode().equals("live");

        if (ibApiButton == null) {
            this.automater.logMessage("Unexpected window found");
            LogWindowContents(window);
            throw new Exception("IB API toggle button not found");
        }
        if (!ibApiButton.isSelected()) {
            this.automater.logMessage("Click button: [" + buttonIbApiText + "]");
            ibApiButton.doClick();
        }

        String buttonTradingModeText = isLiveTradingMode ? "Live Trading" : "Paper Trading";
        JToggleButton tradingModeButton = Common.getToggleButton(window, buttonTradingModeText);
        if (tradingModeButton == null) {
            throw new Exception("Trading Mode toggle button not found");
        }
        if (!tradingModeButton.isSelected()) {
            this.automater.logMessage("Click button: [" + buttonTradingModeText + "]");
            tradingModeButton.doClick();
        }

        this.automater.logMessage("Trading mode: " + this.automater.getSettings().getTradingMode());

        JTextField userNameTextField = Common.getTextField(window, 0);
        if (userNameTextField == null) {
            throw new Exception("IB API user name text field not found");
        }
        userNameTextField.setText(this.automater.getSettings().getUserName());

        JTextField passwordTextField = Common.getTextField(window, 1);
        if (passwordTextField == null) {
            throw new Exception("IB API password text field not found");
        }
        passwordTextField.setText(this.automater.getSettings().getPassword());

        String useSslText = "Use SSL";
        JCheckBox useSslCheckbox = Common.getCheckBox(window, useSslText);
        if (useSslCheckbox == null) {
            this.automater.logMessage("Use SSL checkbox not found");
        }
        else {
            if (!useSslCheckbox.isSelected()) {
                this.automater.logMessage("Select checkbox: [" + useSslText + "]");
                useSslCheckbox.setSelected(true);
            }
        }

        String loginButtonText = isLiveTradingMode ? "Log In" : "Paper Log In";
        JButton loginButton = Common.getButton(window, loginButtonText);
        if (loginButton == null) {
            throw new Exception("Login button not found");
        }

        if (!loginButton.isEnabled()) {
            this.automater.logMessage("Login failed: invalid characters in credentials");
            return false;
        }

        this.automater.logMessage("Click button: [" + loginButtonText + "]");
        loginButton.doClick();

        return true;
    }

    /**
     * Detects the gateway showing its login window again after a 2FA request of the start, without asking to re-login.
     * - logs in again, until the maximum number of 2FA attempts is reached
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleLoginWindowShownAgain(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_ACTIVATED ||
            !this.twoFactorWindowClosedByGateway ||
            window != this.automater.getMainWindow()) {
            return false;
        }

        // the window that follows a confirmed login becomes the main one, and has no login button
        boolean isLiveTradingMode = this.automater.getSettings().getTradingMode().equals("live");
        if (Common.getButton(window, isLiveTradingMode ? "Log In" : "Paper Log In") == null) {
            return false;
        }

        this.twoFactorWindowClosedByGateway = false;
        this.automater.logMessage("2FA request closed by the gateway, back at the login window");
        this.retryLoginAfterTwoFactorFailure();

        return true;
    }

    /**
     * Logs in again after a failed 2FA request, or reports that the maximum number of attempts was reached
     */
    private void retryLoginAfterTwoFactorFailure() {
        if (this.twoFactorConfirmationAttempts >= this.maxTwoFactorConfirmationAttempts) {
            this.reportTwoFactorMaximumAttemptsReached();
            return;
        }
        if (this.loginRetryPending) {
            return;
        }
        this.loginRetryPending = true;
        this.automater.logMessage("New login attempt with 2FA");

        new Thread(()-> {
            try {
                // IB considers a failed 2FA as a failed login attempt
                // so we wait before retrying to avoid the "Too many failed login attempts" error
                Thread.sleep(this.twoFactorRetryDelayMillis * this.twoFactorConfirmationAttempts);

                // execute asynchronously on the AWT event dispatching thread
                SwingUtilities.invokeLater(() -> {
                    if (!this.loginRetryPending) {
                        return;
                    }
                    this.loginRetryPending = false;
                    try {
                        Window mainWindow = automater.getMainWindow();
                        HandleLoginWindow(mainWindow, WindowEvent.WINDOW_OPENED);
                    } catch (Exception e) {
                        automater.logMessage("HandleLoginWindow error: " + e.getMessage());
                    }
                });
            } catch (Exception e) {
                this.loginRetryPending = false;
                automater.logMessage("HandleLoginWindow error: " + e.getMessage());
            }
        }).start();
    }

    /**
     * Detects and handles the login failed window.
     * - logs the error message text
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    boolean HandleLoginFailedWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);
        // IB Gateway 10.50 can reject the credentials in a dialog of another title, with IB's own message
        String windowText = Common.isDialog(window) ? GetWindowText(window).trim() : "";

        boolean knownTitle = title != null && (title.equals("Login failed")
                || title.equals("Unrecognized Username or Password"));

        if (knownTitle || windowText.contains("Invalid username or password")) {
            JTextPane textPane = Common.getTextPane(window);
            String text = windowText;
            if (textPane != null) {
                text = textPane.getText().replaceAll("\\<.*?>", " ").trim();
            }

            // a dialog of another title only holds IB's rejection of the credentials: its own line has IBAutomater report it
            // even in IB's reset window, where it ignores the login failures of the titles above
            this.automater.logMessage((knownTitle ? "Login failed: " : "Login failed, invalid credentials: ") + text);

            JButton button = Common.getButton(window, "OK");
            if (button != null) {
                this.automater.logMessage("Click button: [OK]");
                button.doClick();
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Server Disconnected window.
     * - clicks the "OK" button
     * - closes the main window
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleServerDisconnectedWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String text = GetWindowText(window);

        if (text != null && text.contains("Connection to server failed: Server disconnected, please try again")) {
            this.automater.logMessage(text);

            JButton button = Common.getButton(window, "OK");
            if (button != null) {
                this.automater.logMessage("Click button: [OK]");
                button.doClick();
            }

            this.automater.logMessage("Server disconnection detected, closing IBGateway.");

            CloseMainWindow();

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the window of IB's routine expiry of the security tokens, which requires a full login:
     * a soft restart would reuse the expired session.
     * - clicks the "OK" button
     * - closes the main window
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    boolean HandleSecurityTokensExpiredWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        // the text pane's HTML breaks the message into lines
        String text = GetWindowText(window).replaceAll("\\s+", " ").trim();

        if (text.contains("Connection to server failed: The security tokens associated with your")) {
            this.automater.logMessage(text);

            JButton button = Common.getButton(window, "OK");
            if (button != null) {
                this.automater.logMessage("Click button: [OK]");
                button.doClick();
            }

            this.automater.logMessage("Security tokens expired, closing IBGateway.");

            CloseMainWindow();

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the "Too many failed login attempts" window.
     * - clicks the "OK" button
     * - closes the main window
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleTooManyFailedLoginAttemptsWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String text = GetWindowText(window);

        if (text != null && text.contains("Too many failed login attempts")) {
            this.automater.logMessage(text);

            JButton button = Common.getButton(window, "OK");
            if (button != null) {
                this.automater.logMessage("Click button: [OK]");
                button.doClick();
            }

            this.automater.logMessage("Too many failed login attempts, closing IBGateway.");

            CloseMainWindow();

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Password Notice window.
     * - logs the error message text
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandlePasswordNoticeWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.contains("Password Notice")) {
            JTextPane textPane = Common.getTextPane(window);
            String text = "";
            if (textPane != null) {
                text = textPane.getText().replaceAll("\\<.*?>", " ").trim();
            }

            this.automater.logMessage("Login failed: " + text);

            JButton button = Common.getButton(window, "OK");
            if (button != null) {
                this.automater.logMessage("Click button: [OK]");
                button.doClick();
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Initialization window.
     * - starts the {@link GetMainWindowTask} task to find the main window
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleInitializationWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_CLOSED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.contains("Starting application...")) {
            // The main window might not be completely initialized at this point,
            // so we start a task and wait 30 seconds maximum for the window to be ready.

            RunInitializationUsingThread();
            RunRestartWatcher();
            RunShutdownWatcher();

            return true;
        }

        return false;
    }

    /**
     * Will start a thread which will get the main window and setup our settings
     *
     */
    private void RunInitializationUsingThread() {
        new Thread(()-> {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            Future<Window> future = executor.submit(new GetMainWindowTask(this.automater));
            try {
                future.get(30, TimeUnit.SECONDS);
            } catch (InterruptedException | ExecutionException | TimeoutException e) {
                this.automater.logError(e);
            }
            executor.shutdown();
        }).start();
    }

    /**
     * Will start a thread which will monitor for restart requests and trigger a restart when detected
     *
     */
    @SuppressWarnings("SleepWhileInLoop")
    private void RunRestartWatcher() {
        new Thread(()-> {
            this.automater.logMessage("Start running restart watcher thread...");
            while (true) {
                try {
                    File file = new File("restart");
                    if(file.exists()) {
                        file.delete();
                        this.automater.logMessage("Restart request detected, starting restart...");
                        this.restartNow = true;
                        RunInitializationUsingThread();
                    }

                    Thread.sleep(1000 * 10);
                } catch (InterruptedException ex) {
                    // stopped
                }
            }
        }).start();
    }

    /**
     * Will start a thread which will get the main window and trigger shutdown
     */
    private void RunShutdownUsingThread() {
        new Thread(()-> {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            Future<Window> future = executor.submit(new ShutdownTask(this.automater));
            try {
                future.get(30, TimeUnit.SECONDS);
            } catch (InterruptedException | ExecutionException | TimeoutException e) {
                this.automater.logError(e);
            }
            executor.shutdown();
        }).start();
    }

    /**
     * Will start a thread which will monitor for and trigger shutdown
     */
    @SuppressWarnings("SleepWhileInLoop")
    private void RunShutdownWatcher() {
        new Thread(()-> {
            this.automater.logMessage("Start running shutdown watcher thread...");
            while (true) {
                try {
                    File file = new File("shutdown");
                    if (file.exists()) {
                        file.delete();
                        this.automater.logMessage("Shutdown request detected. Shutting down...");
                        RunShutdownUsingThread();
                        break;
                    }

                    Thread.sleep(1000);
                } catch (InterruptedException ex) {
                    // stopped
                }
            }
        }).start();
    }

    /**
     * Detects and handles the Paper Trading warning windows: the one at login,
     * and the one about the account no longer operating in "Preview" mode, which opens on the first order
     * - clicks the "I understand and accept" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    boolean HandlePaperTradingAccountWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        // until it is accepted, the gateway holds every order with error 2139
        // the gateway's HTML text wraps lines and may keep entities or non-breaking spaces such as &nbsp;: all count as spaces
        String windowText = GetWindowText(window).replaceAll("&#?\\w+;|[\\s\\u00a0]+", " ").replaceAll(" +", " ").toLowerCase();
        if (Common.getLabel(window, "This is not a brokerage account") == null
            && !windowText.contains("paper trading account is no longer operating in")) {
            return false;
        }

        String buttonText = "I understand and accept";
        JButton button = Common.getButton(window, buttonText);

        if (button != null) {
            this.automater.logMessage("Click button: [" + buttonText + "]");
            button.doClick();
        }
        else {
            throw new Exception("Button not found: [" + buttonText + "]");
        }

        return true;
    }

    /**
     * Detects and handles the Unsupported Version window.
     * - logs the error message text
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleUnsupportedVersionWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String message;
        JOptionPane optionPane = Common.getOptionPane(window, "is no longer supported");
        if (optionPane == null) {
            message = GetWindowText(window).toLowerCase().replaceAll("\\<.*?>","").replace("\n", " ");
            if (!message.contains("minimum supported version") && !message.contains("will be desupported on")) {
                return false;
            }
        }
        else {
            message = optionPane.getMessage().toString().toLowerCase().replaceAll("\\<.*?>","").replace("\n", " ");
        }

        this.automater.logMessage("IBGateway message: [" + message + "]");

        String buttonText = "OK";
        JButton button = Common.getButton(window, buttonText);

        if (button != null) {
            this.automater.logMessage("Click button: [" + buttonText + "]");
            button.doClick();
        }
        else {
            throw new Exception("Button not found: [" + buttonText + "]");
        }

        return true;
    }

    /**
     * Detects and handles the Configuration window.
     * - in the Configuration/API/Settings panel:
     *   - deselects the "Read-Only API" check box
     *   - sets the API Port Number
     *   - selects the "Create API message log file" check box
     *   - deselects the "Maintain and resubmit orders when connection is restored" check box
     * - in the Configuration/API/Precautions panel:
     *   - selects the "Bypass Order Precautions for API Orders" check box
     * - in the Configuration/Lock and Exit panel:
     *   - selects the "Auto restart" check box
     * - if requested, opens the Export IB logs window
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    boolean HandleConfigurationWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);
        if (title == null || !title.contains(" Configuration")) {
            return false;
        }

        JTree tree = Common.getTree(window);
        if (tree == null) {
            throw new Exception("Configuration tree not found");
        }

        Common.selectTreeNode(tree, new TreePath(new String[]{"Configuration", "API", "Settings"}));

        String readOnlyApiText = "Read-Only API";
        JCheckBox readOnlyApi = Common.getCheckBox(window, readOnlyApiText);
        if (readOnlyApi == null) {
            throw new Exception("Read-Only API check box not found");
        }
        if (readOnlyApi.isSelected()) {
            this.automater.logMessage("Unselect checkbox: [" + readOnlyApiText + "]");
            readOnlyApi.setSelected(false);
        }

        JTextField portNumber = Common.getTextField(window, 0);
        if (portNumber == null) {
            throw new Exception("API Port Number text field not found");
        }
        String portText = Integer.toString(this.automater.getSettings().getPortNumber());
        this.automater.logMessage("Set API port textbox value: [" + portText + "]");
        portNumber.setText(portText);

        String createApiLogText = "Create API message log file";
        JCheckBox createApiLog = Common.getCheckBox(window, createApiLogText);
        if (createApiLog == null) {
            throw new Exception("'Create API message log file' check box not found");
        }
        if (!createApiLog.isSelected()) {
            this.automater.logMessage("Select checkbox: [" + createApiLogText + "]");
            createApiLog.setSelected(true);
        }

        // v1040+, on by default: an order request reaching the gateway after it lost IB would be held and sent once the
        // connection is back, after the client stopped waiting for it. Off, it is rejected like the requests that follow
        String resubmitOrdersText = "Maintain and resubmit orders when connection is restored";
        // v1050 ends the label with a period
        JCheckBox resubmitOrders = Common.getCheckBox(window, resubmitOrdersText + ".");
        if (resubmitOrders == null) {
            resubmitOrders = Common.getCheckBox(window, resubmitOrdersText);
        }
        if (resubmitOrders != null && resubmitOrders.isSelected()) {
            this.automater.logMessage("Unselect checkbox: [" + resubmitOrdersText + "]");
            resubmitOrders.setSelected(false);
        }

        Common.selectTreeNode(tree, new TreePath(new String[]{"Configuration", "API", "Precautions"}));

        String bypassOrderPrecautionsText = "Bypass Order Precautions for API Orders";
        JCheckBox bypassOrderPrecautions = Common.getCheckBox(window, bypassOrderPrecautionsText);
        if (bypassOrderPrecautions == null) {
            throw new Exception("Bypass Order Precautions check box not found");
        }

        // Select every "Bypass ... for API Orders" precaution check box so that order
        // confirmation/warning dialogs are not shown for API orders. Enabling only the main
        // "Bypass Order Precautions for API Orders" is not enough (e.g. Financial Advisor
        // accounts still get warnings), so we select all of them. The Precautions panel is
        // the only configuration panel with "Bypass"-prefixed check boxes.
        for (Component component : Common.getComponents(window)) {
            if (component instanceof JCheckBox) {
                JCheckBox checkBox = (JCheckBox) component;
                String checkBoxText = checkBox.getText();
                if (checkBoxText == null) {
                    continue;
                }
                this.automater.logMessage("Checkbox: [" + checkBoxText + "] - Selected: [" + checkBox.isSelected() + "]");
                if (checkBoxText.startsWith("Bypass") && !checkBox.isSelected()) {
                    this.automater.logMessage("Select checkbox: [" + checkBoxText + "]");
                    checkBox.setSelected(true);
                }
            }
        }

        Common.selectTreeNode(tree, new TreePath(new String[]{"Configuration", "Lock and Exit"}));

        String autoRestartText = "Auto restart";
        JRadioButton autoRestart = Common.getRadioButton(window, autoRestartText);
        if (autoRestart == null) {
            throw new Exception("Auto restart radio button not found");
        }
        if (!autoRestart.isSelected()) {
            this.automater.logMessage("Select radio button: [" + autoRestartText + "]");
            autoRestart.setSelected(true);
        }

        JRadioButton amButton = Common.getRadioButton(window, "AM");
        if (amButton == null) {
            throw new Exception("Auto restart AM button not found");
        }
        JRadioButton pmButton = Common.getRadioButton(window, "PM");
        if (pmButton == null) {
            throw new Exception("Auto restart PM button not found");
        }

        JTextField restartTimeField = Common.getTextField(window, 0);
        if (restartTimeField == null) {
            throw new Exception("Restart time text field not found");
        }
        DateTimeFormatter dtf = DateTimeFormatter.ofPattern("hh:mma");
        // defaults
        String restartTime = "11:45";
        JRadioButton timeButton = pmButton;
        if(this.restartNow) {
            this.restartNow = false;
            // will restart in 2 minutes
            LocalDateTime now = LocalDateTime.now().plusMinutes(2);
            String completeTime = dtf.format(now);
            restartTime = completeTime.substring(0, 5);
            if("am".equals(completeTime.substring(5).toLowerCase())){
                timeButton = amButton;
            }
        }

        this.automater.logMessage("Set restart time value: [" + restartTime + "]");
        restartTimeField.setText(restartTime);
        if (!timeButton.isSelected()) {
            this.automater.logMessage("Select radio button: [" + timeButton.getText()+ "]");
            timeButton.setSelected(true);
        }
        else {
            this.automater.logMessage("Radio button: [" + timeButton.getText()+ "] already selected");
        }

        JButton okButton = Common.getButton(window, "OK");
        if (okButton == null) {
            throw new Exception("OK button not found");
        }
        this.automater.logMessage("Click button: [OK]");
        okButton.doClick();

        if (this.automater.getSettings().getExportIbGatewayLogs()) {
            SaveIBLogs();
        }

        if (!this.loginCompleted) {
            // the first login completed, so the last 2FA request, if there was one, was confirmed
            if (this.twoFactorConfirmationAttempts > 0) {
                this.automater.logMessage("2FA confirmation success");
                this.twoFactorConfirmationAttempts = 0;
            }
            this.loginCompleted = true;
        }

        // the line tells the start the login completed: it waits for a login messages window and for its page to ask for nothing
        Thread configured = new Thread(() -> {
            try {
                Thread.sleep(this.loginMessagesOpenMillis);
                synchronized (this.loginMessagesLock) {
                    while (this.loginMessagesPending > 0) {
                        this.loginMessagesLock.wait();
                    }
                    if (this.accountTaskRequired) {
                        return;
                    }
                }
            }
            catch (InterruptedException exception) {
            }
            this.automater.logMessage("Configuration settings updated.");
        });
        configured.setDaemon(true);
        configured.start();

        return true;
    }

    /**
     * Detects and handles the Existing Session Detected window.
     * - clicks the "Exit Application" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleExistingSessionDetectedWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.equals("Existing session detected")) {
            String buttonText = "Exit Application";
            JButton button = Common.getButton(window, buttonText);
            if (button == null) {
                // new gateway uses another name
                buttonText = "Cancel";
                button = Common.getButton(window, buttonText);
            }

            if (button != null) {
                this.automater.logMessage("Click button: [" + buttonText + "]");
                button.doClick();
            }
            else {
                throw new Exception("Button not found: [" + buttonText + "]");
            }

            return true;
        }

        return false;
    }

    /**
     * Logs that the maximum number of 2FA attempts was reached.
     * During the start, both the 2FA timeout and the Re-login Required window can get here, and it is logged once
     */
    private void reportTwoFactorMaximumAttemptsReached() {
        if (this.loginCompleted || !this.twoFactorMaximumAttemptsReported) {
            this.twoFactorMaximumAttemptsReported = true;
            this.automater.logMessage("2FA maximum attempts reached");
        }
    }

    /**
     * Detects and handles the Re-login Required window.
     * - clicks the "Re-login" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleReloginRequiredWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.equals("Re-login is required")) {
            if (this.twoFactorConfirmationAttempts >= this.maxTwoFactorConfirmationAttempts) {
                this.automater.logMessage("Skipping Re-login, maximum attempts reached");

                JButton cancel = Common.getButton(window, "Cancel");
                if (cancel != null) {
                    this.automater.logMessage("Click button: [Cancel]");
                    cancel.doClick();
                }
                else {
                    throw new Exception("Button not found: [Cancel]");
                }
                if (!this.loginCompleted) {
                    // ends the start with the 2FA timeout error instead of waiting for the initialization timeout
                    this.reportTwoFactorMaximumAttemptsReached();
                }
                return true;
            }

            String buttonText = "Re-login";
            JButton button = Common.getButton(window, buttonText);

            if (button != null) {
                this.automater.logMessage("Click button: [" + buttonText + "]");
                button.doClick();
                // the re-login is the login in progress now: no waiting one over it
                this.loginRetryPending = false;
            }
            else {
                throw new Exception("Button not found: [" + buttonText + "]");
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Financial Advisor warning window.
     * - logs the window structure
     * - clicks the "Yes" button
     * - checks whether the window closed after the click
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleFinancialAdvisorWarningWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.contains("Financial Advisor Warning")) {
            
            LogWindowContents(window);

            String buttonText = "Yes";
            JButton button = Common.getButton(window, buttonText);

            if (button != null) {
                if (!button.isEnabled()) {
                    // doClick() on a disabled button is a silent no-op
                    this.automater.logMessage("Error: Financial Advisor Warning window: the [" + buttonText + "] button is disabled.");
                }
                this.automater.logMessage("Click button: [" + buttonText + "]");
                button.doClick();

                // The flagged order is not transmitted until this window closes,
                // so check whether the click was effective
                new Thread(()-> {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }

                    if (window.isDisplayable()) {
                        this.automater.logMessage("Error: Financial Advisor Warning window still open after clicking [" + buttonText + "], the order will not be transmitted");
                        // an exception here would be uncaught on the EDT, eventDispatched cannot cover this path
                        SwingUtilities.invokeLater(() -> {
                            try {
                                LogWindowContents(window);
                            } catch (Exception e) {
                                this.automater.logError(e);
                            }
                        });
                    }
                }).start();
            }
            else {
                throw new Exception("Button not found: [" + buttonText + "]");
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Exit Session Setting window.
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleExitSessionSettingWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_ACTIVATED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.contains("Exit Session Setting")) {
            String text = String.join(" ", Common.getLabelTextLines(window));
            this.automater.logMessage("Content: " + text);

            String buttonText = "OK";
            JButton button = Common.getButton(window, buttonText);

            if (button != null) {
                this.automater.logMessage("Click button: [" + buttonText + "]");
                button.doClick();
            }
            else {
                throw new Exception("Button not found: [" + buttonText + "]");
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the API support not available window (e.g. for IBKR Lite accounts).
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleApiNotAvailableWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title == null) {
            JTextPane textPane = Common.getTextPane(window);
            String text = "";
            if (textPane != null) {
                text = textPane.getText().replaceAll("\\<.*?>", " ").trim();
            }

            if (!text.contains("API support is not available for accounts that support free trading."))
            {
                return false;
            }

            this.automater.logMessage(text);

            JButton button = Common.getButton(window, "OK");
            if (button != null) {
                this.automater.logMessage("Click button: [OK]");
                button.doClick();
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the AutoRestart confirmation window.
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleEnableAutoRestartConfirmationWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        JTextPane textPane = Common.getTextPane(window);
        String text = "";
        if (textPane != null) {
            text = textPane.getText().replaceAll("\\<.*?>", " ").trim();
        }

        if (!text.contains("You have elected to have your trading platform restart automatically"))
        {
            return false;
        }

        this.automater.logMessage(text);

        JButton button = Common.getButton(window, "OK");
        if (button != null) {
            this.automater.logMessage("Click button: [OK]");
            button.doClick();
        }

        return true;
    }

    /**
     * Detects and handles the AutoRestart Token Expired window.
     * - clicks the "OK" button
     * - closes the main window
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleAutoRestartTokenExpiredWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        if (Common.getLabel(window, "Soft token=0 received instead of expected permanent") == null) {
            return false;
        }

        String buttonText = "OK";
        JButton button = Common.getButton(window, buttonText);

        if (button != null) {
            this.automater.logMessage("Click button: [" + buttonText + "]");
            button.doClick();
        }
        else {
            throw new Exception("Button not found: [" + buttonText + "]");
        }

        // we can do this only once, to avoid closing the restarted process
        if (!this.isAutoRestartTokenExpired)
        {
            this.isAutoRestartTokenExpired = true;

            this.automater.logMessage("Auto-restart token expired, closing IBGateway");

            CloseMainWindow();
        }

        return true;
    }

    /**
     * Detects and handles the AutoRestart Now window.
     * - clicks the "No" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleAutoRestartNowWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String text = GetWindowText(window);

        if (text != null && text.contains("Would you like to restart now?"))
        {
            this.automater.logMessage(text);

            JButton button = Common.getButton(window, "No");
            if (button != null) {
                this.automater.logMessage("Click button: [No]");
                button.doClick();
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Two Factor Authentication window.
     * - if the window is still open 150 seconds after it was opened, it is closed as a timeout and other two attempts to login are performed
     * - until the first login completes, the window closing earlier is no confirmation: the gateway also closes it when
     * the confirmation fails, then asks to re-login. After that, it is taken as a confirmation
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleTwoFactorAuthenticationWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED && eventId != WindowEvent.WINDOW_CLOSED) {
            return false;
        }

        String title = Common.getTitle(window);
        if (title != null && title.equalsIgnoreCase("Second Factor Authentication")) {
            JTextArea textArea = Common.getTextArea(window);
            if(textArea != null && textArea.getText().equalsIgnoreCase("Select second factor device")) {
                if (eventId == WindowEvent.WINDOW_OPENED) {
                    // we need to select the 2fa method
                    JButton button = Common.getButton(window, "OK");
                    if(button != null) {
                        JList list = Common.getList(window);
                        if(list != null) {
                            ListModel listModel = ((JList) list).getModel();
                            boolean foundIbKey = false;
                            for (int i = 0; i < listModel.getSize(); i++) {
                                String entry = listModel.getElementAt(i).toString().trim();
                                this.automater.logMessage("2FA method: " + entry);
                                if (entry.equalsIgnoreCase("IB Key")) {
                                    foundIbKey = true;
                                    list.setSelectedIndex(i);
                                }
                            }

                            if(foundIbKey) {
                                button.doClick();
                            } else {
                                throw new Exception("Failed to find supported 2FA method 'IB Key'");
                            }
                            return true;
                        }
                    }
                    // unexpected
                    return false;
                }
                // 2fa selection window closed
                return true;
            }
            else if (eventId == WindowEvent.WINDOW_OPENED) {
                this.twoFactorConfirmationAttempts++;
                this.automater.logMessage("twoFactorConfirmationAttempts: " + this.twoFactorConfirmationAttempts + "/" + this.maxTwoFactorConfirmationAttempts);
                
                final ScheduledExecutorService executor = Executors.newScheduledThreadPool(1);
                this.twoFATimeoutFuture = executor.schedule(() -> {
                    try {                       
                        this.automater.logMessage("Closing 2FA window after timeout");
                        String buttonText = "Cancel";
                        JButton button = Common.getButton(window, buttonText);
                        if (button != null) {
                            this.automater.logMessage("Click button: [" + buttonText + "]");
                            button.doClick();
                        }
                    } catch (Exception e) {
                        // Shouldn't happen
                        this.automater.logMessage("Close 2FA window execute error: " + e.getMessage());
                        throw e;
                    }
                }, 150, TimeUnit.SECONDS);
                
                return true;
            }
            else if (eventId == WindowEvent.WINDOW_CLOSED) {
                if (this.twoFATimeoutFuture != null && this.twoFATimeoutFuture.isDone() && !this.twoFATimeoutFuture.isCancelled()) {
                    this.twoFATimeoutFuture = null;
                    this.automater.logMessage("2FA confirmation timeout");
                    this.retryLoginAfterTwoFactorFailure();
                }
                else {
                    if (this.twoFATimeoutFuture != null) {
                        this.twoFATimeoutFuture.cancel(true);
                        this.twoFATimeoutFuture = null;
                    }
                    if (this.loginCompleted) {
                        this.automater.logMessage("2FA confirmation success");
                        this.twoFactorConfirmationAttempts = 0;
                    }
                    else {
                        // not a confirmation yet: the gateway also closes the window when the confirmation fails, then asks to re-login
                        this.automater.logMessage("2FA window closed");
                        this.twoFactorWindowClosedByGateway = true;
                    }
                }
                return true;
            }
        }

        return false;
    }

    /**
     * Detects and handles the Display Market Data window.
     * - clicks the "I understand - display market data" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleDisplayMarketDataWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String text = GetWindowText(window);

        if (text != null && text.contains("Bid, Ask and Last Size Display Update"))
        {
            this.automater.logMessage(text);

            String buttonText = "I understand - display market data";
            JButton button = Common.getButton(window, buttonText);
            if (button != null) {
                this.automater.logMessage("Click button: [" + buttonText + "]");
                button.doClick();
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Use SSL Encryption window.
     * - clicks the "Reconnect using SSL" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleUseSslEncryptionWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.contains("Use SSL encryption")) {

            String buttonText = "Reconnect using SSL";
            JButton button = Common.getButton(window, buttonText);
            if (button != null) {
                this.automater.logMessage("Click button: [" + buttonText + "]");
                button.doClick();
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the order confirmation/warning windows.
     * These windows share the same layout: a message, a
     * "Don't display this message again." check box and an
     * "Accept and Continue" button (e.g. "Market Order Confirmation",
     * "Cash Quantity Order Warning"). The window is detected by the
     * presence of the "Accept and Continue" button rather than by its
     * title, so any such confirmation window is handled.
     * - reads the message shown to the user and logs it so the brokerage
     *   can surface it to the user as a message
     * - selects the "Don't display this message again." check box
     * - clicks the "Accept and Continue" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleOrderConfirmationWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String buttonText = "Accept and Continue";
        JButton button = Common.getButton(window, buttonText);
        if (button == null) {
            // not an order confirmation window
            return false;
        }

        String title = Common.getTitle(window);
        String content = GetWindowText(window).replaceAll("\\s+", " ").trim();
        String message = (title != null && !title.isEmpty() ? title + ": " : "") + content;

        // the brokerage surfaces this line to the user as a BrokerageMessage
        this.automater.logMessage("Order confirmation window: " + message);

        String checkBoxText = "Don't display this message again.";
        JCheckBox checkBox = Common.getCheckBox(window, checkBoxText);
        if (checkBox == null) {
            // try without the trailing period
            checkBox = Common.getCheckBox(window, checkBoxText.substring(0, checkBoxText.length() - 1));
        }
        if (checkBox != null) {
            if (!checkBox.isSelected()) {
                this.automater.logMessage("Select checkbox: [" + checkBoxText + "]");
                checkBox.setSelected(true);
            }
        }
        else {
            this.automater.logMessage("Checkbox not found: [" + checkBoxText + "]");
        }

        this.automater.logMessage("Click button: [" + buttonText + "]");
        button.doClick();

        return true;
    }

    /**
     * Returns whether the given window title is known.
     *
     * @param title The window title
     *
     * @return Returns true if the window title is known, false otherwise
     */
    private boolean IsKnownWindowTitle(String title) {
        if (title == null) {
            return false;
        }

        if (title.equals("Second Factor Authentication") ||
            title.equals("Security Code Card Authentication") ||
            title.equals("Enter security code")) {
            return true;
        }

        return false;
    }

    /**
     * Gets the text content of the window (labels, text panes and text areas only).
     *
     * @param window The window instance
     *
     * @return Returns the text content of the window
     */
    private String GetWindowText(Window window) {
        String text = "";

        JTextPane textPane = Common.getTextPane(window);
        if (textPane != null) {
            String t = textPane.getText();
            if (t != null) {
                text += t.replaceAll("\\<.*?>", " ").trim();
            }
        }

        JTextArea textArea = Common.getTextArea(window);
        if (textArea != null) {
            String t = textArea.getText();
            if (t != null) {
                text += " " + t.replaceAll("\\<.*?>", " ").trim();
            }
        }

        text += " " + String.join(" ", Common.getLabelTextLines(window));

        return text;
    }

    /**
     * Detects and handles an unknown message window.
     * - if requested, opens the Export IB logs window
     * - logs the window structure
     * - clicks the "OK" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleUnknownMessageWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String windowName = window.getName();
        if (windowName == null) {
            return false;
        }

        String title = Common.getTitle(window);
        if (IsKnownWindowTitle(title)) {
            return false;
        }

        if (windowName.startsWith("dialog"))
        {
            LogWindowContents(window);

            String text = GetWindowText(window);

            if (this.automater.getSettings().getExportIbGatewayLogs()) {
                SaveIBLogs();
            }

            this.automater.logMessage("Unknown message window detected: " + text);

            return true;
        }

        // newer gateway versions name their windows "IBKR Gateway" instead of "dialogN",
        // so dump the contents of any unhandled window regardless of its name,
        // without emitting the "Unknown message window detected" error marker.
        // The main window cannot be excluded by identity alone: its WINDOW_OPENED event can
        // arrive before it is registered, so we also skip any window with the File/Close menu
        // (the main window fingerprint, cf. ShutdownTask) to avoid dumping the whole frame
        if (window != this.automater.getMainWindow()
            && Common.getMenuItem(window, "File", "Close") == null)
        {
            LogWindowContents(window);

            this.automater.logMessage("Unhandled window detected - Window title: [" + title + "]");

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the View Logs window.
     * - clicks the "Export Today Logs..." button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleViewLogsWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.contains("View Logs")) {

            String buttonText = "Export Today Logs...";
            JButton button = Common.getButton(window, buttonText);
            if (button != null) {
                if (button.isEnabled()) {
                    this.viewLogsWindow = window;
                    this.automater.logMessage("Click button: [" + buttonText + "]");
                    button.doClick();
                }
                else {
                    buttonText = "Cancel";
                    button = Common.getButton(window, buttonText);
                    if (button != null) {
                        this.automater.logMessage("Click button: [" + buttonText + "]");
                        button.doClick();
                    }
                }
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Enter Export Filename window.
     * - clicks the "Open" button
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleExportFileNameWindow(Window window, int eventId) {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        String title = Common.getTitle(window);

        if (title != null && title.contains("Enter export filename")) {

            String buttonText = "Open";
            JButton button = Common.getButton(window, buttonText);
            if (button != null) {
                this.automater.logMessage("Click button: [" + buttonText + "]");
                button.doClick();
            }

            return true;
        }

        return false;
    }

    /**
     * Detects and handles the Export Finished window.
     * - clicks the "OK" button
     * - clicks the "Cancel" button on the parent window (View Logs)
     *
     * @param window The window instance
     * @param eventId The id of the window event
     *
     * @return Returns true if the window was detected and handled
     */
    private boolean HandleExportFinishedWindow(Window window, int eventId) throws Exception {
        if (eventId != WindowEvent.WINDOW_OPENED) {
            return false;
        }

        if (Common.getOptionPane(window, "Finished exporting logs") == null) {
            return false;
        }

        JButton button = Common.getButton(window, "OK");
        if (button != null) {
            this.automater.logMessage("Click button: [OK]");
            button.doClick();
        }
        this.automater.logMessage("Finished exporting logs, closing export logs window");

        String buttonText = "Cancel";
        JButton cancelButton = Common.getButton(this.viewLogsWindow, buttonText);
        if (cancelButton != null) {
            this.viewLogsWindow = null;
            this.automater.logMessage("Click button: [" + buttonText + "]");
            cancelButton.doClick();
        }

        return true;
    }

    /**
     * Closes the main window.
     */
    @SuppressWarnings("SleepWhileInLoop")
    private void CloseMainWindow()
    {
        new Thread(()-> {
            this.automater.logMessage("CloseMainWindow thread started");

            ExecutorService executor = Executors.newSingleThreadExecutor();

            executor.execute(() -> {
                try {
                    Window mainWindow = this.automater.getMainWindow();

                    // The main window can still be unknown at this point, e.g. after an auto-restart
                    // the "auto-restart token expired" dialog can open before the new main window
                    // is registered, so we find it like ShutdownTask does instead of failing
                    // with a null reference and leaving the gateway running
                    for (int attempt = 0; mainWindow == null && attempt < 20; attempt++) {
                        this.automater.logMessage("Main window not found, waiting...");
                        Thread.sleep(1000);

                        for (Window window : Window.getWindows()) {
                            if (Common.getMenuItem(window, "File", "Close") != null) {
                                mainWindow = window;
                                break;
                            }
                        }
                    }

                    if (mainWindow == null) {
                        this.automater.logMessage("Main window not found, giving up");
                        return;
                    }

                    this.automater.logMessage("Closing main window - Window title: [" + Common.getTitle(mainWindow) + "] - Window name: [" + mainWindow.getName() + "]");
                    ((JFrame) mainWindow).setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                    WindowEvent closingEvent = new WindowEvent(mainWindow, WindowEvent.WINDOW_CLOSING);
                    Toolkit.getDefaultToolkit().getSystemEventQueue().postEvent(closingEvent);
                    this.automater.logMessage("Close main window message sent");
                } catch (Exception e) {
                    this.automater.logMessage("CloseMainWindow execute error: " + e.getMessage());
                }
            });

            executor.shutdown();

            try {
                if (!executor.awaitTermination(30, TimeUnit.SECONDS))
                {
                    this.automater.logMessage("Timeout in execution of CloseMainWindow");
                }
            } catch (InterruptedException e) {
                this.automater.logMessage("CloseMainWindow await error: " + e.getMessage());
            }

            // Every caller needs the gateway process to exit: the client waits for the process
            // exit to perform a cold start with full authentication, so a gateway left running
            // here would stay alive but unauthenticated. If the close does not complete within
            // the grace period below, we exit the process as a last resort.
            //
            // Give the close time to take effect, but stop as soon as it has: a window that is
            // still displayable means the close did not complete, while a succeeding close has
            // already disposed its windows. We poll rather than sleeping a flat interval so the
            // happy path returns promptly instead of holding the JVM alive on this non-daemon
            // thread for the whole period. We cannot rely on getMainWindow() here (it can be
            // unregistered in the very scenario above), hence the displayable-window check.
            // Note the client waits 90 seconds for this process to exit before stopping it
            // externally, so this fallback (~30s worst case) must stay well within that budget.
            try {
                for (int attempt = 0; attempt < 30; attempt++) {
                    Thread.sleep(1000);

                    boolean isAnyWindowDisplayable = false;
                    for (Window window : Window.getWindows()) {
                        if (window.isDisplayable()) {
                            isAnyWindowDisplayable = true;
                            break;
                        }
                    }

                    if (!isAnyWindowDisplayable) {
                        this.automater.logMessage("CloseMainWindow thread ended");
                        return;
                    }
                }
            } catch (InterruptedException e) {
                // ignored
            }

            this.automater.logMessage("IBGateway did not close after CloseMainWindow, exiting the process");
            System.exit(0);

        }).start();
    }

    /**
     * Logs the structure of the specified window.
     *
     * @param window The window instance
     */
    private void LogWindowContents(Window window) {
        List<Component> components = Common.getComponents(window);

        this.automater.logMessage("DEBUG: Window title: [" + Common.getTitle(window) + "] - Window name: [" + window.getName() + "]");

        components.forEach((component) -> {
            String text = "";
            if (component instanceof JLabel)
            {
                text = " - JLabel Text: [" + ((JLabel) component).getText() + "]";
            }
            else if (component instanceof JTextPane)
            {
                text = " - JTextPane Text: [" + ((JTextPane) component).getText() + "]";
            }
            else if (component instanceof JTextField)
            {
                text = " - JTextField Text: [" + ((JTextField) component).getText() + "]";
            }
            else if (component instanceof JTextArea)
            {
                text = " - JTextArea Text: [" + ((JTextArea) component).getText() + "]";
            }
            else if (component instanceof JCheckBox)
            {
                JCheckBox checkBox = (JCheckBox) component;
                text = " - JCheckBox Text: [" + checkBox.getText() + "] - Selected: [" + checkBox.isSelected() + "] - Enabled: [" + checkBox.isEnabled() + "]";
            }
            else if (component instanceof JButton)
            {
                JButton button = (JButton) component;
                text = " - JButton Text: [" + button.getText() + "] - Enabled: [" + button.isEnabled() + "]";
            }
            else if (component instanceof JOptionPane)
            {
                // getMessage() can be null, which would abort the whole dump mid-window
                text = " - JOptionPane Message: [" + String.valueOf(((JOptionPane) component).getMessage()) + "]";
            }
            this.automater.logMessage("DEBUG: - Component: [" + component.toString() + "]" + text);
        });
    }

    /**
     * Clicks the File/Gateway Logs menu item.
     */
    private void SaveIBLogs()
    {
        if (this.viewLogsWindow != null) {
            // we are already exporting the logs, let's not request it again because we keep state through 'this.viewLogsWindow'
            // trying to export twice at the same time will overrite this variable and the export window will remain open.
            // seen this happen when we detect an unknown window at start where we are already storing the logs
            this.automater.logMessage("Skip export gateway logs request, it's already being executed!");
            return;
        }

        Window window = this.automater.getMainWindow();
        if (window != null) {
            JMenuItem menuItem = Common.getMenuItem(window, "File", "Gateway Logs");
            if (menuItem != null) {
                menuItem.doClick();
            }
            else {
                this.automater.logMessage("Gateway Logs menu not found.");
            }

            JMenuItem apiLogsButton = Common.getMenuItem(window, "File", "API Logs");
            if (apiLogsButton != null) {
                apiLogsButton.doClick();
            }
            else {
                this.automater.logMessage("API Logs menu not found.");
            }
        }
    }
}
