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
        return listener;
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

    private static void waitForClick(AtomicInteger clicks) throws Exception {
        for (int i = 0; i < 200 && clicks.get() == 0; i++) {
            Thread.sleep(10);
        }
    }

    private static List<String> readLog() throws Exception {
        return Files.readAllLines(Paths.get("IBAutomater.log"));
    }

    @Test
    public void StopsReloggingInAfterTheMaximumTwoFactorAttempts() throws Exception {
        WindowEventListener listener = createListener();

        for (int attempt = 1; attempt <= 2; attempt++) {
            ReloginDialog reloginDialog = failTwoFactorConfirmation(listener);
            waitForClick(reloginDialog.reloginClicks);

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
    public void WaitsBeforeReloggingInAfterAFailedTwoFactorConfirmation() throws Exception {
        WindowEventListener listener = createListener();
        listener.twoFactorRetryDelayMillis = 60000;

        ReloginDialog reloginDialog = failTwoFactorConfirmation(listener);

        assertEquals(0, reloginDialog.reloginClicks.get());
        assertEquals(0, reloginDialog.cancelClicks.get());
    }

    @Test
    public void ReLogsInAtOnceWithoutAFailedTwoFactorConfirmation() throws Exception {
        WindowEventListener listener = createListener();
        listener.twoFactorRetryDelayMillis = 60000;
        ReloginDialog reloginDialog = new ReloginDialog();

        dispatch(listener, reloginDialog, WindowEvent.WINDOW_OPENED);

        assertEquals(1, reloginDialog.reloginClicks.get());
        assertEquals(0, reloginDialog.cancelClicks.get());
    }

    @Test
    public void StartsCountingAgainOnceTheLoginCompletes() throws Exception {
        WindowEventListener listener = createListener();
        for (int attempt = 1; attempt <= 2; attempt++) {
            waitForClick(failTwoFactorConfirmation(listener).reloginClicks);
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
}
