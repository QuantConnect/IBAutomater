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
using System.Reflection;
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

        [TestCase("Login messages: Required to continue", " - Login messages: Required to continue")]
        [TestCase("Login messages: ", "")]
        public void StartKeepsTheAccountTaskFailureWhileWaitingForItsText(string loginMessages, string expectedErrorMessageEnd)
        {
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n" + Log("Unknown message window detected: Login Messages") + "sleep 1\n"
                + Log(loginMessages) + WaitForShutdown);
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + expectedErrorMessageEnd));
            Assert.That(_automater.GetLastStartResult().ErrorMessage, Is.EqualTo(result.ErrorMessage));
            Assert.That(_automater.Start(false).ErrorMessage, Is.EqualTo(result.ErrorMessage));
            _automater.Stop();
            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(exitResult.ErrorMessage, Is.EqualTo(result.ErrorMessage));
        }

        [Test]
        public void StartReturnsWhileASubscriberOfTheTextsBatchCallsIsRunning()
        {
            // the text and an ordinary line are read together, the subscriber of the second one waiting for the start's lock
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n" + Log("Login messages: Required to continue", "Window event: Login Messages closed")
                + WaitForShutdown);
            var isRunningReturned = new ManualResetEventSlim();
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data == "Window event: Login Messages closed")
                {
                    // bounded so the test ends if they wait for each other
                    if (Task.Run(_automater.IsRunning).Wait(TimeSpan.FromSeconds(20)))
                    {
                        isRunningReturned.Set();
                    }
                }
            };

            var result = _automater.Start(false);

            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
            Assert.That(isRunningReturned.Wait(TimeSpan.FromSeconds(30)), Is.True, "IsRunning() and the start waited for each other");
        }

        [TestCase("2FA maximum attempts reached", "")]
        [TestCase("2FA request closed by the gateway, back at the login window|2FA maximum attempts reached",
            " - IB Gateway closed a request before it was confirmed.")]
        public void StartReportsTheTwoFactorRequestsTheGatewayClosed(string lines, string expectedErrorMessageEnd)
        {
            WriteGateway(Log(lines.Split('|')) + WaitForShutdown);

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.TwoFactorConfirmationTimeout));
            Assert.That(result.ErrorMessage, Is.EqualTo("The two factor authentication request timed out. "
                + "The request must be confirmed within 3 minutes." + expectedErrorMessageEnd));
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
        public void ExitAfterTheStartReportsTheTextOfTheAccountTask()
        {
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n" + Log("Login messages: Required to continue") + WaitForShutdown);
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                // as the brokerage reads it
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };

            var result = _automater.Start(false);
            _automater.Stop();

            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(exitResult.ErrorMessage, Is.EqualTo(result.ErrorMessage));
        }

        [Test]
        public void ExitWhileTheStartWaitsForTheTextReportsTheAccountTaskWithoutIt()
        {
            // the gateway exits on its own before the text is read: only the start's result gets it
            WriteGateway(Log(AccountTaskFailure) + "sleep 2\n");
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult = _automater.GetLastStartResult();
                File.AppendAllText(Path.Combine(_directory, "ibgateway", "IBAutomater.log"), "Login messages: Required to continue\n");
                exited.Set();
            };

            var result = _automater.Start(false);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(exitResult.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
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

        private const string LoginMessagesOpened = "Window event: [WINDOW_OPENED] - Window title: [Login Messages] - Window name: [Login Messages]";

        // the window opens around the configuration, which completes with it open or only once it's closed
        [TestCase(true)]
        [TestCase(false)]
        public void StartSucceedsWhenTheLoginGoesOnAfterTheLoginMessages(bool configurationCompletesWithTheWindowOpen)
        {
            // the Java agent logs the text of a page with no required task about 25 seconds after the window opens, then closes it
            const string configured = "Configuration settings updated.";
            const string loginMessages = "Login messages: Welcome, User Thank You Resume Login";
            WriteGateway(Log(LoginMessagesOpened) + (configurationCompletesWithTheWindowOpen
                ? Log(configured) + "sleep 4\n" + Log(loginMessages)
                : "sleep 4\n" + Log(loginMessages, configured)) + WaitForShutdown);

            var stopwatch = Stopwatch.StartNew();
            var result = _automater.Start(false);

            Assert.That(result.HasError, Is.False);
            Assert.That(_automater.GetLastStartResult().HasError, Is.False);
            // the start waits for the Java agent to decide on the window
            Assert.That(stopwatch.Elapsed, Is.GreaterThan(TimeSpan.FromSeconds(4)));
        }

        // the two lines are read together, in either order
        [TestCase(LoginMessagesOpened, "Configuration settings updated.")]
        [TestCase("Configuration settings updated.", LoginMessagesOpened)]
        public void StartReportsTheRequiredAccountTaskOfAWindowOpenedAsTheConfigurationCompletes(string firstLine, string secondLine)
        {
            // the login is already configured when the Java agent reads the page and fails it
            WriteGateway(Log(firstLine, secondLine) + "sleep 4\n"
                + Log(AccountTaskFailure, "Login messages: Required to continue") + WaitForShutdown);

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + " - Login messages: Required to continue"));
        }

        // the configuration completes with the window open, or waits for it to be closed
        [TestCase(true, false)]
        [TestCase(false, false)]
        // the gateway exits before the window's line is read from the log
        [TestCase(false, true)]
        public void StartReportsAnAccountTaskWhenTheGatewayExitsBeforeTheLoginMessagesAreRead(bool configurationCompleted, bool exitsFirst)
        {
            typeof(IBAutomater).GetField("_initializationTimeout", BindingFlags.Instance | BindingFlags.NonPublic)
                .SetValue(_automater, TimeSpan.FromSeconds(20));
            WriteGateway(Log(LoginMessagesOpened) + (configurationCompleted ? Log("Configuration settings updated.") : string.Empty)
                + (exitsFirst ? string.Empty : "sleep 2\n"));
            var output = new ConcurrentQueue<string>();
            _automater.OutputDataReceived += (_, e) => output.Enqueue(e.Data);
            var errorCodeAtExit = ErrorCode.None;
            _automater.Exited += (_, _) => errorCodeAtExit = _automater.GetLastStartResult().ErrorCode;

            var stopwatch = Stopwatch.StartNew();
            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage));
            // the start doesn't wait for its initialization timeout, whose line the client takes as a 2FA request left unconfirmed
            Assert.That(stopwatch.Elapsed, Is.LessThan(TimeSpan.FromSeconds(15)));
            Assert.That(output, Has.None.Contains("IB Automater initialization timeout"));
            if (!exitsFirst)
            {
                // the exit of a gateway whose window was known is reported with the failure
                Assert.That(errorCodeAtExit, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
            }
        }

        [Test]
        public void RestartReportsAnAccountTaskWhenTheRelaunchedGatewayExitsBeforeTheLoginMessagesAreRead()
        {
            // the gateway logs in, then restarts; the relaunched one opens the login messages window and exits before its page is read
            WriteGateway("if [ -f \"$directory/restarted\" ]; then\n" + Log(LoginMessagesOpened, "Configuration settings updated.") + "sleep 2\nexit\nfi\n"
                + "touch \"$directory/restarted\"\n" + Log("IBGateway started", "Configuration settings updated.") + "sleep 2\n"
                + Log("Restart in progress") + "sleep 2\n");
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) => exited.Set();
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();
            var output = new ConcurrentQueue<string>();
            _automater.OutputDataReceived += (_, e) => output.Enqueue(e.Data);

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            // the relaunched gateway's exit isn't another auto-restart, and gives the gateway its name back
            Assert.That(File.Exists(Path.Combine(_directory, "ibgateway", "ibgateway")), Is.True);
            Assert.That(output, Has.One.EqualTo("Waiting for IBGateway auto-restart"));
            Assert.That(restarted.IsSet, Is.False);
            Assert.That(_automater.GetLastStartResult().ErrorCode, Is.EqualTo(ErrorCode.LoginFailedAccountTasksRequired));
        }

        [TestCase(LoginMessagesOpened, "Login messages: Welcome, User Thank You Resume Login", ErrorCode.LoginFailedAccountTasksRequired,
            " - Login messages: Welcome, User Thank You Resume Login")]
        [TestCase(LoginMessagesOpened, "Login messages: ", ErrorCode.LoginFailedAccountTasksRequired, "")]
        [TestCase("Window event: Authenticating", "Window event: Authenticating", ErrorCode.InitializationTimeout, null)]
        public void StartReportsTheLoginMessagesWhenTheLoginDoesNotGoOnAfterThem(string firstLine, string secondLine, ErrorCode expectedErrorCode,
            string expectedErrorMessageEnd)
        {
            typeof(IBAutomater).GetField("_initializationTimeout", BindingFlags.Instance | BindingFlags.NonPublic)
                .SetValue(_automater, TimeSpan.FromSeconds(5));
            WriteGateway(Log(firstLine, secondLine) + WaitForShutdown);
            var output = new ConcurrentQueue<string>();
            _automater.OutputDataReceived += (_, e) => output.Enqueue(e.Data);

            var result = _automater.Start(false);

            Assert.That(result.ErrorCode, Is.EqualTo(expectedErrorCode));
            // the client takes the timeout line as a 2FA request left unconfirmed
            Assert.That(output.Count(text => text.Contains("IB Automater initialization timeout", StringComparison.InvariantCulture)),
                Is.EqualTo(expectedErrorCode == ErrorCode.InitializationTimeout ? 1 : 0));
            if (expectedErrorMessageEnd != null)
            {
                Assert.That(result.ErrorMessage, Is.EqualTo(AccountTaskErrorMessage + expectedErrorMessageEnd));
            }
            Assert.That(_automater.GetLastStartResult().ErrorMessage, Is.EqualTo(result.ErrorMessage));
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

        [TestCase(false, "False")]
        [TestCase(true, "True -J-DCHANNEL=stable -J-DchannelChanged=false -J-Drestart=session")]
        public void RestartLogsInOnlyWhenTheGatewayLeftNoAutoRestartFile(bool autoRestartFileLeft, string expectedRelaunch)
        {
            // the relaunched gateway records the Java agent's restart setting, the last line of its configuration, and
            // the arguments after the configuration folder; the first one logs in, then restarts
            var leaveAutoRestartFile = autoRestartFileLeft ? "mkdir -p \"$directory/session\"\ntouch \"$directory/session/autorestart\"\n" : string.Empty;
            WriteGateway("if [ -f \"$directory/restarted\" ]; then\necho \"$(tail -n 1 \"${2##*=}\") ${*:4}\" > \"$directory/relaunch\"\n"
                + Log("Configuration settings updated.") + WaitForShutdown + "exit\nfi\n"
                + "touch \"$directory/restarted\"\n" + Log("Configuration settings updated.") + "sleep 2\n" + leaveAutoRestartFile
                + Log("Restart in progress") + "sleep 2\n");
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();
            var output = new ConcurrentQueue<string>();
            _automater.OutputDataReceived += (_, e) => output.Enqueue(e.Data);

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(restarted.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(File.ReadAllText(Path.Combine(_directory, "ibgateway", "relaunch")).Trim(), Is.EqualTo(expectedRelaunch));
            Assert.That(output.Count(line => line.StartsWith("IB Gateway auto-restart could not be completed.", StringComparison.InvariantCulture)),
                Is.EqualTo(autoRestartFileLeft ? 0 : 1));
            Assert.That(_automater.IsRunning(), Is.True);
        }

        private class ResetWindowIBAutomater : IBAutomater
        {
            public ResetWindowIBAutomater(string ibDirectory)
                : base(ibDirectory, "1034", "user", "password", "paper", 4002, false)
            {
            }

            public override bool IsWithinScheduledServerResetTimes() => true;
        }

        [TestCase("Login failed, invalid credentials: Invalid username or password.", ErrorCode.LoginFailed)]
        // the reset can fail the login of valid credentials
        [TestCase("Login failed: Connection to server failed", ErrorCode.None)]
        public void StartInTheResetWindowFailsOnlyWhenTheCredentialsAreRejected(string loginFailure, ErrorCode expectedErrorCode)
        {
            _automater.Dispose();
            _automater = new ResetWindowIBAutomater(Path.Combine(_directory, "ibgateway"));
            WriteGateway(Log(loginFailure) + WaitForShutdown);

            Assert.That(_automater.Start(false).ErrorCode, Is.EqualTo(expectedErrorCode));
        }

        private const string SecurityTokensExpiredDialog = "Connection to server failed: The security tokens associated with your login"
            + " credentials have expired (routinely) in accordance with our security protocols. Please manually enter your username"
            + " and password to access IB Gateway.";
        private const string SecurityTokensExpiredWindowOpened = "Window event: [WINDOW_OPENED] - Window title: [IBKR Gateway] - Window name: [dialog1]";

        // the start runs the IBAutomater.sh of the working directory: this one stands for the gateway of each start in turn, running the
        // given lines of script, after recording the restart setting the start gave its Java agent
        private void WriteGateways(params string[] scripts)
        {
            var cases = string.Join(string.Empty, scripts.Select((script, i) => $"{i}) {script};;\n"));
            WriteGateway("count=$(cat \"$directory/count\" 2>/dev/null || echo 0)\necho $((count + 1)) > \"$directory/count\"\n"
                + "tail -n 1 \"${2#*=}\" > \"$directory/restart-setting-$count\"\n" + $"case $count in\n{cases}esac\n");
        }

        [Test]
        public void RestartReportsTheExitOfARelaunchedGatewayWhoseSecurityTokensExpired()
        {
            // the gateway logs in, then restarts; IB expired the session's security tokens, so the relaunched one closes at the dialog
            WriteGateways(
                Log("Configuration settings updated.") + "sleep 2\nmkdir -p \"$directory/session\"\ntouch \"$directory/session/autorestart\"\n"
                    + Log("Restart in progress") + "sleep 2\n",
                Log(SecurityTokensExpiredWindowOpened, SecurityTokensExpiredDialog, "Security tokens expired, closing IBGateway.") + "sleep 2\n",
                Log("Configuration settings updated.") + WaitForShutdown);
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                // as the brokerage reads it: no error, so it starts the gateway again with a full login
                exitResult ??= _automater.GetLastStartResult();
                exited.Set();
            };
            var restarted = false;
            _automater.Restarted += (_, _) => restarted = true;

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True, "the restart waited for its timeout after the gateway closed");
            Assert.That(exitResult.HasError, Is.False);
            Assert.That(restarted, Is.False);
            Assert.That(_automater.IsRunning(), Is.False);

            Assert.That(_automater.Start(false).HasError, Is.False);
            Assert.That(File.ReadAllText(Path.Combine(_directory, "ibgateway", "restart-setting-1")).Trim(), Is.EqualTo("True"));
            Assert.That(File.ReadAllText(Path.Combine(_directory, "ibgateway", "restart-setting-2")).Trim(), Is.EqualTo("False"));
        }

        [Test]
        public void ExitOfAGatewayWhoseSecurityTokensExpiredReportsNoError()
        {
            // IB expires the session's security tokens while the gateway is logged in: it closes at the dialog
            WriteGateways(
                Log("Configuration settings updated.") + "sleep 2\n"
                    + Log(SecurityTokensExpiredWindowOpened, SecurityTokensExpiredDialog, "Security tokens expired, closing IBGateway.")
                    + "sleep 2\n",
                Log("Configuration settings updated.") + WaitForShutdown);
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.HasError, Is.False);
            Assert.That(_automater.Start(false).HasError, Is.False);
            Assert.That(File.ReadAllText(Path.Combine(_directory, "ibgateway", "restart-setting-1")).Trim(), Is.EqualTo("False"));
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
