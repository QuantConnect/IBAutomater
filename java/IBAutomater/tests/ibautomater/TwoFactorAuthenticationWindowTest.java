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

import java.awt.Window;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.junit.jupiter.api.Test;

/**
 * Drives the 2FA and re-login handlers with windows built like the gateway's, never shown on screen
 */
public class TwoFactorAuthenticationWindowTest {

    private static final String AUTHENTICATION_NOT_COMPLETED = "Gateway back at the login window, authentication not completed";
    private static final String MAXIMUM_ATTEMPTS_REACHED = "2FA maximum attempts reached";
    private static final String CONFIRMATION_SUCCESS = "2FA confirmation success";

    private static class ReloginDialog extends JDialog {
        final AtomicInteger reloginClicks = new AtomicInteger();
        final AtomicInteger cancelClicks = new AtomicInteger();

        ReloginDialog() {
            this.setTitle("Re-login is required");
            JButton relogin = new JButton("Re-login");
            relogin.addActionListener(e -> this.reloginClicks.incrementAndGet());
            JButton cancel = new JButton("Cancel");
            cancel.addActionListener(e -> this.cancelClicks.incrementAndGet());

            JPanel panel = new JPanel();
            panel.add(relogin);
            panel.add(cancel);
            this.setContentPane(panel);
        }
    }

    private static JDialog createTwoFactorDialog() {
        JDialog dialog = new JDialog();
        dialog.setTitle("Second Factor Authentication");
        JPanel panel = new JPanel();
        panel.add(new JLabel("IBKR Mobile notification sent"));
        panel.add(new JButton("Cancel"));
        dialog.setContentPane(panel);
        return dialog;
    }

    private static WindowEventListener createListener() {
        WindowEventListener listener = new WindowEventListener(new IBAutomater("user", "password", "paper", 4002, false, false));
        listener.twoFactorRetryDelayMillis = 10;
        listener.authenticationFailureDelayMillis = 100;
        return listener;
    }

    private static LoginWindowTest.LoginFrame logIn(WindowEventListener listener) {
        LoginWindowTest.LoginFrame loginFrame = new LoginWindowTest.LoginFrame("Paper Log In", true);
        dispatch(listener, loginFrame, WindowEvent.WINDOW_OPENED);
        assertEquals(1, loginFrame.loginClicks.get());
        return loginFrame;
    }

    /**
     * The gateway opens the 2FA window and closes it itself, unconfirmed, then shows its login window again
     */
    private static void failTwoFactorConfirmationBackToLogin(WindowEventListener listener, Window loginFrame) {
        JDialog twoFactorDialog = createTwoFactorDialog();
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_OPENED);
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_CLOSED);
        dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);
    }

    private static void assertLoginClicks(int expected, LoginWindowTest.LoginFrame loginFrame) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (loginFrame.loginClicks.get() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        // long enough for a login that shouldn't happen to show up
        Thread.sleep(300);
        assertEquals(expected, loginFrame.loginClicks.get());
    }

    private static void dispatch(WindowEventListener listener, Window window, int eventId) {
        listener.eventDispatched(new WindowEvent(window, eventId));
    }

    /**
     * The gateway opens the 2FA window and closes it itself, unconfirmed, then asks to re-login
     */
    private static ReloginDialog failTwoFactorConfirmation(WindowEventListener listener) {
        JDialog twoFactorDialog = createTwoFactorDialog();
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_OPENED);
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_CLOSED);

        ReloginDialog reloginDialog = new ReloginDialog();
        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);
        return reloginDialog;
    }

    private static List<String> readLog() throws Exception {
        return Files.readAllLines(Paths.get("IBAutomater.log"));
    }

    @Test
    public void StopsReloggingInAfterTheMaximumTwoFactorAttempts() throws Exception {
        WindowEventListener listener = createListener();

        for (int attempt = 1; attempt <= 2; attempt++) {
            ReloginDialog reloginDialog = failTwoFactorConfirmation(listener);

            assertEquals(1, reloginDialog.reloginClicks.get());
            assertEquals(0, reloginDialog.cancelClicks.get());
        }
        assertFalse(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));

        ReloginDialog lastReloginDialog = failTwoFactorConfirmation(listener);

        assertEquals(1, lastReloginDialog.cancelClicks.get());
        assertEquals(0, lastReloginDialog.reloginClicks.get());
        // the line the C# side ends the start on, with the 2FA timeout error
        assertTrue(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));
    }

    @Test
    public void ReLogsInAtOnceWithoutAFailedTwoFactorConfirmation() throws Exception {
        WindowEventListener listener = createListener();
        ReloginDialog reloginDialog = new ReloginDialog();

        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(1, reloginDialog.reloginClicks.get());
        assertEquals(0, reloginDialog.cancelClicks.get());
    }

    @Test
    public void StartsCountingAgainOnceTheLoginCompletes() throws Exception {
        WindowEventListener listener = createListener();
        for (int attempt = 1; attempt <= 2; attempt++) {
            failTwoFactorConfirmation(listener);
        }

        // the third request is confirmed: the gateway closes the 2FA window and the login goes on to the configuration
        JDialog twoFactorDialog = createTwoFactorDialog();
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_OPENED);
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_CLOSED);
        assertFalse(readLog().contains(CONFIRMATION_SUCCESS));
        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);
        assertTrue(readLog().contains(CONFIRMATION_SUCCESS));

        ReloginDialog reloginDialog = new ReloginDialog();
        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(1, reloginDialog.reloginClicks.get());
        assertEquals(0, reloginDialog.cancelClicks.get());
        assertFalse(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));
    }

    @Test
    public void DoesNotReportATwoFactorConfirmationWhenNoneWasRequested() throws Exception {
        WindowEventListener listener = createListener();

        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);

        assertTrue(readLog().contains("Configuration settings updated."));
        assertFalse(readLog().contains(CONFIRMATION_SUCCESS));
    }

    @Test
    public void KeepsReloggingInARunningSessionAfterApprovedTwoFactorRequests() throws Exception {
        WindowEventListener listener = createListener();
        // the start: the 2FA request is approved and the login completes
        JDialog twoFactorDialog = createTwoFactorDialog();
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_OPENED);
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_CLOSED);
        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);

        // the running session is asked to re-login, and each 2FA request is approved
        for (int relogin = 1; relogin <= 3; relogin++) {
            ReloginDialog reloginDialog = new ReloginDialog();
            dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);
            twoFactorDialog = createTwoFactorDialog();
            dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_OPENED);
            dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_CLOSED);
        }

        ReloginDialog reloginDialog = new ReloginDialog();
        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(0, reloginDialog.cancelClicks.get());
        assertEquals(1, reloginDialog.reloginClicks.get());
        assertFalse(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));
    }

    @Test
    public void LeavesAPendingTwoFactorRequestAloneWhenTheConfigurationIsAppliedAgain() throws Exception {
        WindowEventListener listener = createListener();
        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);

        // a 2FA request is pending in the running session when the configuration is applied again
        dispatch(listener, createTwoFactorDialog(), WindowEvent.WINDOW_OPENED);
        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);

        assertFalse(readLog().contains(CONFIRMATION_SUCCESS));

        // the pending request still counts: two more reach the maximum
        dispatch(listener, createTwoFactorDialog(), WindowEvent.WINDOW_OPENED);
        dispatch(listener, createTwoFactorDialog(), WindowEvent.WINDOW_OPENED);
        ReloginDialog reloginDialog = new ReloginDialog();
        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(1, reloginDialog.cancelClicks.get());
        assertEquals(0, reloginDialog.reloginClicks.get());
    }

    @Test
    public void DoesNotReportTheMaximumAttemptsWhenSkippingTheReloginOfARunningSession() throws Exception {
        WindowEventListener listener = createListener();
        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);

        for (int request = 1; request <= 3; request++) {
            dispatch(listener, createTwoFactorDialog(), WindowEvent.WINDOW_OPENED);
        }
        ReloginDialog reloginDialog = new ReloginDialog();
        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(1, reloginDialog.cancelClicks.get());
        assertFalse(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));
    }

    @Test
    public void ReportsTheMaximumAttemptsOnceDuringTheStart() throws Exception {
        WindowEventListener listener = createListener();
        for (int attempt = 1; attempt <= 3; attempt++) {
            failTwoFactorConfirmation(listener);
        }

        ReloginDialog reloginDialog = new ReloginDialog();
        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(1, reloginDialog.cancelClicks.get());
        assertEquals(1, readLog().stream().filter(MAXIMUM_ATTEMPTS_REACHED::equals).count());
    }

    @Test
    public void LogsInAgainWhenTheGatewayGoesBackToTheLoginWindow() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);

        failTwoFactorConfirmationBackToLogin(listener, loginFrame);

        assertLoginClicks(2, loginFrame);
        assertFalse(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));
    }

    @Test
    public void LeavesTheLoginWindowAloneAfterAReLogin() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        ReloginDialog reloginDialog = failTwoFactorConfirmation(listener);
        assertEquals(1, reloginDialog.reloginClicks.get());

        dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);

        assertLoginClicks(1, loginFrame);
    }

    @Test
    public void DropsTheWaitingLoginWhenTheGatewayAsksToReLogin() throws Exception {
        WindowEventListener listener = createListener();
        listener.twoFactorRetryDelayMillis = 300;
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        failTwoFactorConfirmationBackToLogin(listener, loginFrame);

        ReloginDialog reloginDialog = new ReloginDialog();
        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(1, reloginDialog.reloginClicks.get());
        Thread.sleep(600);
        assertLoginClicks(1, loginFrame);
    }

    @Test
    public void ReportsTheMaximumAttemptsWhenTheGatewayKeepsGoingBackToTheLoginWindow() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);

        for (int attempt = 1; attempt <= 2; attempt++) {
            failTwoFactorConfirmationBackToLogin(listener, loginFrame);
            assertLoginClicks(attempt + 1, loginFrame);
        }
        assertFalse(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));

        failTwoFactorConfirmationBackToLogin(listener, loginFrame);

        assertLoginClicks(3, loginFrame);
        assertEquals(1, readLog().stream().filter(MAXIMUM_ATTEMPTS_REACHED::equals).count());
    }

    @Test
    public void LeavesTheLoginWindowAloneWithoutATwoFactorRequest() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);

        dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);

        assertLoginClicks(1, loginFrame);
    }

    @Test
    public void LogsInAgainWhenTheLoginWindowComesBackWithItsPasswordCleared() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        // the gateway clears the password at the login and disables the button until it is filled in again
        loginFrame.password.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { this.changedUpdate(e); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { this.changedUpdate(e); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                loginFrame.loginButton.setEnabled(loginFrame.password.getPassword().length > 0);
            }
        });
        loginFrame.password.setText("");
        assertFalse(loginFrame.loginButton.isEnabled());

        failTwoFactorConfirmationBackToLogin(listener, loginFrame);

        assertLoginClicks(2, loginFrame);
        assertFalse(readLog().contains(MAXIMUM_ATTEMPTS_REACHED));
    }

    @Test
    public void LeavesTheLoginWindowAloneOnceTheLoginCompletes() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        JDialog twoFactorDialog = createTwoFactorDialog();
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_OPENED);
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_CLOSED);
        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);

        dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);

        assertLoginClicks(1, loginFrame);
    }

    @Test
    public void LeavesTheWindowThatFollowsAConfirmedLoginAlone() throws Exception {
        IBAutomater automater = new IBAutomater("user", "password", "paper", 4002, false, false);
        WindowEventListener listener = new WindowEventListener(automater);
        logIn(listener);
        JDialog twoFactorDialog = createTwoFactorDialog();
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_OPENED);
        dispatch(listener, twoFactorDialog, WindowEvent.WINDOW_CLOSED);

        // the gateway's next window becomes the main one and is activated before any window opens
        javax.swing.JFrame postLoginFrame = new javax.swing.JFrame("IBKR Gateway");
        automater.setMainWindow(postLoginFrame);
        dispatch(listener, postLoginFrame, WindowEvent.WINDOW_ACTIVATED);

        assertFalse(readLog().contains("2FA request closed by the gateway, back at the login window"));
    }

    @Test
    public void ReportsTheLoginWindowComingBackWhileTheGatewayAuthenticates() throws Exception {
        String[] progressTitles = {
            "Authenticating (trying for another 18 seconds)...",
            "Connecting to server...",
            "Attempt 1: connection error, will retry in 4 seconds..."
        };
        for (String progressTitle : progressTitles) {
            WindowEventListener listener = createListener();
            LoginWindowTest.LoginFrame loginFrame = logIn(listener);
            dispatch(listener, new javax.swing.JFrame(progressTitle), WindowEvent.WINDOW_OPENED);

            dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);
            // the gateway gave up once: a later activation is no other failure
            dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);

            // not at once: the window with the gateway's error can still open
            assertFalse(readLog().contains(AUTHENTICATION_NOT_COMPLETED), progressTitle);
            long deadline = System.currentTimeMillis() + 5000;
            while (!readLog().contains(AUTHENTICATION_NOT_COMPLETED) && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            Thread.sleep(300);
            assertEquals(1, readLog().stream().filter(AUTHENTICATION_NOT_COMPLETED::equals).count(), progressTitle);
            // logging in again wouldn't help, and adds failed logins
            assertLoginClicks(1, loginFrame);
        }
    }

    @Test
    public void LeavesTheLoginWindowAloneWhenAnotherWindowFollowsTheAuthentication() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        dispatch(listener, new javax.swing.JFrame("Authenticating..."), WindowEvent.WINDOW_OPENED);
        // a failed login, an existing session and the re-login prompt each open their own window
        dispatch(listener, new ReloginDialog(), WindowEvent.WINDOW_OPENED);

        dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);

        Thread.sleep(500);
        assertFalse(readLog().contains(AUTHENTICATION_NOT_COMPLETED));
    }

    @Test
    public void LeavesTheReportToTheErrorWindowThatFollowsTheLoginWindow() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        dispatch(listener, new javax.swing.JFrame("Connecting to server (trying for another 19 seconds)..."), WindowEvent.WINDOW_OPENED);

        // on a slow connection the gateway shows its login window again before the window with the error
        dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);
        dispatch(listener, new ReloginDialog(), WindowEvent.WINDOW_OPENED);

        Thread.sleep(500);
        assertFalse(readLog().contains(AUTHENTICATION_NOT_COMPLETED));
    }

    @Test
    public void LogsInAgainAndReportsNoAuthenticationFailureWhenTheGatewayClosesTheTwoFactorWindow() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        dispatch(listener, new javax.swing.JFrame("Authenticating..."), WindowEvent.WINDOW_OPENED);

        failTwoFactorConfirmationBackToLogin(listener, loginFrame);

        assertLoginClicks(2, loginFrame);
        assertFalse(readLog().contains(AUTHENTICATION_NOT_COMPLETED));
    }

    @Test
    public void ReportsNoAuthenticationFailureOnceTheLoginCompletes() throws Exception {
        WindowEventListener listener = createListener();
        LoginWindowTest.LoginFrame loginFrame = logIn(listener);
        dispatch(listener, new javax.swing.JFrame("Authenticating..."), WindowEvent.WINDOW_OPENED);
        dispatch(listener, new ConfigurationWindowTest.ConfigurationFrame(null, false), WindowEvent.WINDOW_OPENED);

        dispatch(listener, loginFrame, WindowEvent.WINDOW_ACTIVATED);

        assertFalse(readLog().contains(AUTHENTICATION_NOT_COMPLETED));
    }
}
