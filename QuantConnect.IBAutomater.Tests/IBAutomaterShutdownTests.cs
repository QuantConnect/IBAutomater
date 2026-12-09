/*
 * QUANTCONNECT.COM - Democratizing Finance, Empowering Individuals.
 * Lean Algorithmic Trading Engine v2.0. Copyright 2014 QuantConnect Corporation.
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

using System;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using NUnit.Framework;

namespace QuantConnect.IBAutomater.Tests
{
    [TestFixture, Platform("Linux"), NonParallelizable]
    public class IBAutomaterShutdownTests
    {
        private string _directory;
        private string _workingDirectory;
        private IBAutomater _automater;
        private ManualResetEventSlim _waitingForLogin;

        [SetUp]
        public void SetUp()
        {
            _directory = Path.Combine(Path.GetTempPath(), $"ibautomater-shutdown-tests-{Guid.NewGuid():N}");
            var gatewayDirectory = Path.Combine(_directory, "ibgateway");
            var jreDirectory = Path.Combine(_directory, "jre");
            Directory.CreateDirectory(Path.Combine(gatewayDirectory, ".install4j"));
            Directory.CreateDirectory(jreDirectory);
            File.WriteAllText(Path.Combine(gatewayDirectory, ".install4j", "pref_jre.cfg"), jreDirectory);
            File.WriteAllText(Path.Combine(gatewayDirectory, "ibgateway"), string.Empty);
            File.WriteAllText(Path.Combine(gatewayDirectory, "ibgateway.vmoptions"), string.Empty);

            // the start runs the IBAutomater.sh of the working directory first: this one stands for a gateway waiting
            // for its login, such as for a 2FA confirmation, until it is stopped, without touching any other process
            _workingDirectory = Path.Combine(_directory, "working");
            Directory.CreateDirectory(_workingDirectory);
            File.WriteAllText(Path.Combine(_workingDirectory, "IBAutomater.sh"),
                "#!/bin/bash\ndirectory=$(dirname \"$1\")\nwhile [ -d \"$directory\" ] && [ ! -f \"$directory/shutdown\" ]; do sleep 0.1; done\n");
            Environment.CurrentDirectory = _workingDirectory;

            _automater = new IBAutomater(gatewayDirectory, "1034", "user", "password", "paper", 4002, false);
            _waitingForLogin = new ManualResetEventSlim();
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data.StartsWith("IBAutomater process started", StringComparison.InvariantCulture))
                {
                    _waitingForLogin.Set();
                }
            };
        }

        [TearDown]
        public void TearDown()
        {
            _automater.Shutdown();
            _automater.Dispose();
            Environment.CurrentDirectory = Path.GetTempPath();
            Directory.Delete(_directory, true);
        }

        [Test]
        public void ShutdownEndsAStartWaitingForTheLogin()
        {
            var start = Task.Run(() => _automater.Start(false));
            Assert.That(_waitingForLogin.Wait(TimeSpan.FromSeconds(30)), Is.True);

            // the start waits up to its 15 minutes initialization timeout, holding the stop until then
            var shutdown = Task.Run(_automater.Shutdown);

            Assert.That(shutdown.Wait(TimeSpan.FromSeconds(30)), Is.True, "Shutdown() waited for the login");
            Assert.That(start.Wait(TimeSpan.FromSeconds(5)), Is.True);
            Assert.That(start.Result.ErrorCode, Is.EqualTo(ErrorCode.Shutdown));
            Assert.That(_automater.IsRunning(), Is.False);
        }

        private const string AccountTaskFailure = "Login failed: a user account-task is required. Please download the IB Gateway"
            + " and follow the instructions provided https://www.interactivebrokers.com/en/trading/ibgateway-stable.php.";
        private const string WaitForShutdown = "while [ -d \"$directory\" ] && [ ! -f \"$directory/shutdown\" ]; do sleep 0.1; done\n";
        private static readonly string AccountTaskErrorMessage = new StartResult(ErrorCode.LoginFailedAccountTasksRequired).ErrorMessage;

        // the start runs the IBAutomater.sh of the working directory: this one stands for a gateway whose Java agent
        // writes the given lines of script to its log, $directory being the gateway's
        private void WriteGateway(string script)
        {
            File.WriteAllText(Path.Combine(_workingDirectory, "IBAutomater.sh"), "#!/bin/bash\ndirectory=$(dirname \"$1\")\n" + script);
        }

        private static string Log(params string[] lines)
        {
            return $"printf '%s\\n' {string.Join(" ", lines.Select(line => $"'{line}'"))} >> \"$directory/IBAutomater.log\"\n";
        }

        [TestCase("Login messages: Required to continue Account Protection with Secure Login System",
            " - Login messages: Required to continue Account Protection with Secure Login System")]
        [TestCase("Login messages: ", "")]
        // page text holding messages of the gateway's log
        [TestCase("Login messages: Waiting for 2FA confirmation Second Factor Authentication [WINDOW_OPENED] Existing session detected"
            + " Configuration settings updated", " - Login messages: Waiting for 2FA confirmation Second Factor Authentication [WINDOW_OPENED]"
            + " Existing session detected Configuration settings updated")]
        public void StartReportsTheLoginMessagesOfARequiredAccountTask(string loginMessages, string expectedErrorMessageEnd)
        {
            // the Java agent fails the login at once, then logs the text of the window later
            WriteGateway(Log(AccountTaskFailure) + "sleep 3\n" + Log(loginMessages) + WaitForShutdown);
            var output = new ConcurrentQueue<string>();
            _automater.OutputDataReceived += (_, e) => output.Enqueue(e.Data);

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + expectedErrorMessageEnd));
            // the page text isn't the gateway's status
            Assert.That(output, Has.None.Contains("Login messages"));
            Assert.That(output, Has.One.EqualTo($"IBAutomater error - Code: LoginFailedAccountTasksRequired Message: {AccountTaskErrorMessage}"));
        }

        [Test]
        public void StartKeepsTheAccountTaskFailureWhileWaitingForItsText()
        {
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n" + Log("Unknown message window detected: Login Messages") + "sleep 1\n"
                + Log("Login messages: Required to continue") + WaitForShutdown);

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
            Assert.That(_automater.Start(false).ErrorMessage, Is.EqualTo(result.ErrorMessage));
        }

        [Test]
        public void StartKeepsTheAccountTaskFailureOfLinesReadTogether()
        {
            // the start reads the failure, another window and the text in one batch of log lines
            WriteGateway(Log(AccountTaskFailure, "Unknown message window detected: Login Messages", "Login messages: Required to continue")
                + WaitForShutdown);
            var output = new ConcurrentQueue<string>();
            _automater.OutputDataReceived += (_, e) => output.Enqueue(e.Data);

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
            Assert.That(_automater.GetLastStartResult().ErrorMessage, Is.EqualTo(result.ErrorMessage));
            Assert.That(output, Has.None.Contains("Login messages"));
            Assert.That(output, Has.One.EqualTo($"IBAutomater error - Code: LoginFailedAccountTasksRequired Message: {AccountTaskErrorMessage}"));
        }

        [Test]
        public void ExitReportsTheTextOfTheAccountTaskReadBeforeIt()
        {
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n" + Log("Login messages: Required to continue") + "sleep 2\n");
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                // as the brokerage reads it
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };
            // the gateway exits, after the text is read, while the start is still reporting the failure
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data.StartsWith("IBAutomater error - Code: LoginFailedAccountTasksRequired", StringComparison.InvariantCulture))
                {
                    exited.Wait(TimeSpan.FromSeconds(30));
                }
            };

            var result = _automater.Start(false);

            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(exitResult.ErrorMessage, Is.EqualTo(result.ErrorMessage));
        }

        [Test]
        public void ExitReportsTheTextTheGatewayLogsRightBeforeExiting()
        {
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n" + Log("Login messages: Required to continue"));
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };

            var result = _automater.Start(false);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
            Assert.That(exitResult.ErrorMessage, Is.EqualTo(result.ErrorMessage));
        }

        [Test]
        public void ExitReportsTheAccountTaskTheGatewayLogsWithItsTextRightBeforeExiting()
        {
            // the failure and the text are written after the last read of the log
            WriteGateway(Log(AccountTaskFailure, "Login messages: Required to continue"));
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };

            var result = _automater.Start(false);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(exitResult.ErrorMessage, Is.EqualTo(result.ErrorMessage));
        }

        [Test]
        public void StartReportsTheAccountTaskFailureReadWhileItPublishesAnotherError()
        {
            WriteGateway(Log("Unknown message window detected: Login Messages") + "sleep 2\n"
                + Log(AccountTaskFailure, "Window event: Login Messages") + "sleep 1\n" + Log("Login messages: Required to continue") + WaitForShutdown);
            var accountTaskRead = new ManualResetEventSlim();
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data == "Window event: Login Messages")
                {
                    accountTaskRead.Set();
                }
                // the status subscriber is still busy with the first error when the account-task failure is read
                else if (e.Data.StartsWith("IBAutomater error - Code: UnknownMessageWindowDetected", StringComparison.InvariantCulture))
                {
                    accountTaskRead.Wait(TimeSpan.FromSeconds(30));
                }
            };

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
        }

        [Test]
        public void StartIgnoresTheAccountTaskOfThePreviousLaunchReadAfterItBegins()
        {
            // the first gateway times out its 2FA, then logs an account task and exits; the next one logs in
            WriteGateway("if [ -f \"$directory/started\" ]; then\n" + Log("Configuration settings updated.") + WaitForShutdown + "exit\nfi\n"
                + "touch \"$directory/started\"\n" + Log("2FA maximum attempts reached") + "sleep 2\n" + Log("Window event: Login Messages", AccountTaskFailure));
            var reading = new ManualResetEventSlim();
            var release = new ManualResetEventSlim();
            var loading = new ManualResetEventSlim();
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data == "Window event: Login Messages")
                {
                    // holds the read of the first gateway's log before its account-task line
                    reading.Set();
                    release.Wait(TimeSpan.FromSeconds(30));
                }
                else if (e.Data.StartsWith("Loading IBGateway", StringComparison.InvariantCulture))
                {
                    loading.Set();
                }
            };

            Assert.That(_automater.Start(false).ErrorCode, Is.EqualTo(ErrorCode.TwoFactorConfirmationTimeout));
            Assert.That(reading.Wait(TimeSpan.FromSeconds(30)), Is.True);
            // the exit handler reads the rest of the log first, so the client retries once the gateway is stopped
            Assert.That(SpinWait.SpinUntil(() => !_automater.IsRunning(), TimeSpan.FromSeconds(30)), Is.True);
            loading.Reset();
            var start = Task.Run(() => _automater.Start(false));
            Assert.That(loading.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Thread.Sleep(1000);
            release.Set();

            Assert.That(start.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(start.Result.HasError, Is.False, start.Result.ErrorMessage);
            Assert.That(_automater.GetLastStartResult().HasError, Is.False);
        }

        [Test]
        public void StartReportsTheAccountTaskFailureOnceTheGatewayExitsWithoutItsText()
        {
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n");

            var stopwatch = Stopwatch.StartNew();
            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage));
            Assert.That(stopwatch.Elapsed, Is.LessThan(TimeSpan.FromSeconds(15)));
        }

        [Test]
        public void ShutdownEndsTheWaitForTheTextOfTheAccountTask()
        {
            WriteGateway(Log(AccountTaskFailure) + WaitForShutdown);
            var failed = new ManualResetEventSlim();
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data.StartsWith("IBAutomater error - Code: LoginFailedAccountTasksRequired", StringComparison.InvariantCulture))
                {
                    failed.Set();
                }
            };

            var start = Task.Run(() => _automater.Start(false));
            Assert.That(failed.Wait(TimeSpan.FromSeconds(30)), Is.True);
            var shutdown = Task.Run(_automater.Shutdown);

            Assert.That(start.Wait(TimeSpan.FromSeconds(5)), Is.True, "Start() waited for the text after the shutdown");
            Assert.That(start.Result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(shutdown.Wait(TimeSpan.FromSeconds(30)), Is.True);
        }

        [Test]
        public void RestartReportsTheAccountTaskFailureOnceTheRelaunchedGatewayExits()
        {
            // the gateway logs in, then restarts; the relaunched one stops at the login messages window and exits
            WriteGateway("if [ -f \"$directory/restarted\" ]; then\n" + Log(AccountTaskFailure) + "sleep 2\nexit\nfi\n"
                + "touch \"$directory/restarted\"\n" + Log("Configuration settings updated.") + "sleep 2\n" + Log("Restart in progress") + "sleep 2\n");
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) => exited.Set();
            var output = new ConcurrentQueue<string>();
            _automater.OutputDataReceived += (_, e) => output.Enqueue(e.Data);

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(20)), Is.True, "the restart waited for the text after the gateway exited");
            // the relaunched gateway's exit isn't another auto-restart, and gives the gateway its name back
            Assert.That(File.Exists(Path.Combine(_directory, "ibgateway", "ibgateway")), Is.True);
            var result = _automater.Start(false);
            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage));
            Assert.That(output, Has.One.EqualTo("Waiting for IBGateway auto-restart"));
        }

        [Test]
        public void RestartReportsTheTextOfTheAccountTaskReadAfterTheRelaunchedStartReturns()
        {
            // the relaunched gateway stops at the login messages window and exits before logging its text
            WriteGateway("if [ -f \"$directory/restarted\" ]; then\n" + Log(AccountTaskFailure) + "sleep 2\nexit\nfi\n"
                + "touch \"$directory/restarted\"\n" + Log("Configuration settings updated.") + "sleep 2\n" + Log("Restart in progress") + "sleep 2\n");
            File.WriteAllText(Path.Combine(_directory, "ibgateway", "launcher.log"), "launcher\n");
            var traced = new ManualResetEventSlim();
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                // the restart's exit, after the relaunched gateway's own
                if (traced.IsSet)
                {
                    exitResult = _automater.GetLastStartResult();
                    exited.Set();
                }
            };
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data.StartsWith("IB launcher log file:", StringComparison.InvariantCulture))
                {
                    // the text reaches the log while the failed restart traces the launcher's log, and is read
                    File.AppendAllText(Path.Combine(_directory, "ibgateway", "IBAutomater.log"), "Login messages: Required to continue\n");
                    Thread.Sleep(2500);
                    traced.Set();
                }
            };

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(exitResult.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
        }

        [Test]
        public void StartReadsTheLogOfItsGatewayFromTheFirstLine()
        {
            // the first gateway times out its 2FA after three lines, the next one writes four lines before the first read
            WriteGateway("if [ -f \"$directory/started\" ]; then\n"
                + Log(AccountTaskFailure, "Window event: Login Messages", "Window event: IB Gateway", "Configuration settings updated.") + "exit\nfi\n"
                + "touch \"$directory/started\"\n" + Log("Window event: Login", "Window event: Second Factor Authentication", "2FA maximum attempts reached"));
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) => exited.Set();

            Assert.That(_automater.Start(false).ErrorCode, Is.EqualTo(ErrorCode.TwoFactorConfirmationTimeout));
            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);

            Assert.That(_automater.Start(false).ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
        }

        [Test]
        public void StartAfterShutdownFails()
        {
            _automater.Shutdown();

            Assert.That(_automater.Start(false).ErrorCode, Is.EqualTo(ErrorCode.Shutdown));
            Assert.That(_waitingForLogin.IsSet, Is.False);
            Assert.That(_automater.IsRunning(), Is.False);
        }
    }
}
