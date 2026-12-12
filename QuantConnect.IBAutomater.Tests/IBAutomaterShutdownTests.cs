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

        [TestCase(false, false, false, ErrorCode.LoginFailed)]
        [TestCase(true, false, false, ErrorCode.None)]
        [TestCase(false, true, true, ErrorCode.None)]
        // the reset window opens, or closes, while the rejection is handled
        [TestCase(false, false, true, ErrorCode.LoginFailed)]
        [TestCase(false, true, false, ErrorCode.None)]
        public void RestartReportsARejectedLoginOnlyWhenItLoggedInOutsideTheReset(bool autoRestartFileLeft, bool withinReset, bool withinResetLater,
            ErrorCode expectedError)
        {
            // the first gateway logs in, then restarts; IB refuses the relaunched one's login, of the credentials without the
            // autorestart file: a rejection outside the reset is a failed login, a refused saved session or reset can be retried
            _automater.Dispose();
            _automater = new ResetWindowAutomater(Path.Combine(_directory, "ibgateway"), withinReset, withinResetLater);
            var leaveAutoRestartFile = autoRestartFileLeft ? "mkdir -p \"$directory/session\"\ntouch \"$directory/session/autorestart\"\n" : string.Empty;
            WriteGateway("if [ -f \"$directory/restarted\" ]; then\n" + Log("Login failed: Unrecognized Username or Password") + "sleep 2\nexit\nfi\n"
                + "touch \"$directory/restarted\"\n" + Log("Configuration settings updated.") + "sleep 2\n" + leaveAutoRestartFile
                + Log("Restart in progress") + "sleep 2\n");
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.ErrorCode, Is.EqualTo(expectedError));
            Assert.That(restarted.IsSet, Is.False);
            Assert.That(_automater.IsRunning(), Is.False);
            // a refused saved session doesn't need the reset window, which a subscriber of its log line could wait on
            Assert.That(((ResetWindowAutomater)_automater).Checks, Is.EqualTo(autoRestartFileLeft ? 0 : 1));
        }

        [TestCase(false)]
        [TestCase(true)]
        public void RestartReportsOnceTheExitOfAGatewayClosedByAnAccountLockout(bool withinReset)
        {
            // the first gateway logs in, then restarts without the autorestart file; the relaunched one closes itself
            // after IB locks the account: its exit ends the restart, which reports it once, and no other gateway is started
            _automater.Dispose();
            _automater = new ResetWindowAutomater(Path.Combine(_directory, "ibgateway"), withinReset, withinReset);
            WriteGateway("run=$(( $(cat \"$directory/runs\" 2>/dev/null || echo 0) + 1 ))\necho $run > \"$directory/runs\"\n"
                + "if [ $run -gt 2 ]; then\nsleep 2\nexit\nfi\n"
                + "if [ $run -eq 2 ]; then\n" + Log("Too many failed login attempts, closing IBGateway.") + "exit\nfi\n"
                + Log("Configuration settings updated.") + "sleep 2\n" + Log("Restart in progress") + "sleep 2\n");
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();
            var exitResults = new ConcurrentQueue<StartResult>();
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResults.Enqueue(_automater.GetLastStartResult());
                exited.Set();
            };

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True, "the restart waited for the login of the closed gateway");
            // another exit, or a third gateway, would follow right after the restart ends
            Thread.Sleep(TimeSpan.FromSeconds(3));
            Assert.That(exitResults.Select(result => result.ErrorCode), Is.EqualTo(new[] { ErrorCode.None }));
            Assert.That(File.ReadAllText(Path.Combine(_directory, "ibgateway", "runs")).Trim(), Is.EqualTo("2"));
            Assert.That(restarted.IsSet, Is.False);
            Assert.That(_automater.IsRunning(), Is.False);
            Assert.That(File.Exists(Path.Combine(_directory, "ibgateway", "ibgateway")), Is.True);
        }

        [Test]
        public void StartKeepsWaitingForTheLoginOfAGatewayClosedByAnAccountLockout()
        {
            // without an auto-restart, the lockout's closing doesn't end the start, which waits for its initialization timeout
            _automater.Dispose();
            _automater = new ResetWindowAutomater(Path.Combine(_directory, "ibgateway"), true, true);
            WriteGateway(Log("Too many failed login attempts, closing IBGateway.") + "exit\n");

            var start = Task.Run(() => _automater.Start(false));

            Assert.That(start.Wait(TimeSpan.FromSeconds(5)), Is.False);
            _automater.Shutdown();
            Assert.That(start.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(start.Result.ErrorCode, Is.EqualTo(ErrorCode.Shutdown));
        }

        [Test]
        public void StopDoesNotRelaunchAGatewayThatLogsARestartAsItCloses()
        {
            // the gateway logs in, then logs a restart once it's stopped, before it exits
            WriteGateway("run=$(( $(cat \"$directory/runs\" 2>/dev/null || echo 0) + 1 ))\necho $run > \"$directory/runs\"\n"
                + Log("Configuration settings updated.") + WaitForShutdown + Log("Restart in progress") + "exit\n");
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();

            Assert.That(_automater.Start(false).HasError, Is.False);
            _automater.Stop();

            Thread.Sleep(TimeSpan.FromSeconds(3));
            Assert.That(File.ReadAllText(Path.Combine(_directory, "ibgateway", "runs")).Trim(), Is.EqualTo("1"));
            Assert.That(restarted.IsSet, Is.False);
            Assert.That(_automater.IsRunning(), Is.False);
        }

        [Test]
        public void RestartReadsTheLogOfTheRelaunchedGatewayFromItsFirstLine()
        {
            // the first gateway logs in, then restarts, both lines read; the relaunched one logs in with as many lines before the first read
            WriteGateway("if [ -f \"$directory/restarted\" ]; then\n" + Log("Window event: IB Gateway", "Configuration settings updated.")
                + WaitForShutdown + "exit\nfi\n"
                + "touch \"$directory/restarted\"\n" + Log("Configuration settings updated.") + "sleep 2\n" + Log("Restart in progress") + "sleep 2\n");
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(restarted.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(_automater.IsRunning(), Is.True);
        }

        [TestCase(1)]
        [TestCase(2)]
        public void RestartReportsARejectedLoginOfTheOutgoingGatewayAsRetryable(int gatewaysStarted)
        {
            // each gateway logs in and restarts; the last one (the first gateway, or the one its restart relaunched from zero)
            // also reports a rejected login before it exits: that isn't its replacement's login, so the client can start again
            _automater.Dispose();
            _automater = new ResetWindowAutomater(Path.Combine(_directory, "ibgateway"), false, false);
            WriteGateway("run=$(( $(cat \"$directory/runs\" 2>/dev/null || echo 0) + 1 ))\necho $run > \"$directory/runs\"\n"
                + $"if [ $run -gt {gatewaysStarted} ]; then\nsleep 2\nexit\nfi\n"
                + Log("Configuration settings updated.") + "sleep 2\n"
                + $"if [ $run -lt {gatewaysStarted} ]; then\n" + Log("Restart in progress") + "sleep 2\nexit\nfi\n"
                + Log("Restart in progress", "Login failed: Unrecognized Username or Password") + "sleep 2\n");
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult = _automater.GetLastStartResult();
                exited.Set();
            };

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.None));
            Assert.That(restarted.IsSet, Is.EqualTo(gatewaysStarted > 1));
            Assert.That(File.ReadAllText(Path.Combine(_directory, "ibgateway", "runs")).Trim(), Is.EqualTo(gatewaysStarted.ToString()));
            Assert.That(_automater.IsRunning(), Is.False);
        }

        [Test]
        public void RestartReportsARejectedLoginOfTheOutgoingGatewayReadWhileItsReplacementStarts()
        {
            // the gateway logs in, restarts and reports a rejected login before it exits; that line is held by its subscriber
            // until the replacement's start writes the Java agent's configuration, or for 5 seconds when the start waits for it
            _automater.Dispose();
            _automater = new ResetWindowAutomater(Path.Combine(_directory, "ibgateway"), false, false);
            WriteGateway("run=$(( $(cat \"$directory/runs\" 2>/dev/null || echo 0) + 1 ))\necho $run > \"$directory/runs\"\n"
                + Log("Configuration settings updated.") + "sleep 2\nif [ $run -gt 1 ]; then\nexit\nfi\n"
                + Log("Restart in progress", "Login failed: Unrecognized Username or Password") + "sleep 1\n");
            var agentConfiguration = Path.Combine(Path.GetDirectoryName(typeof(IBAutomater).Assembly.Location), "IBAutomater.json");
            var held = 0;
            _automater.OutputDataReceived += (_, e) =>
            {
                if (e.Data.StartsWith("Login failed", StringComparison.InvariantCulture) && Interlocked.Exchange(ref held, 1) == 0)
                {
                    var written = File.GetLastWriteTimeUtc(agentConfiguration);
                    var deadline = DateTime.UtcNow.AddSeconds(5);
                    while (File.GetLastWriteTimeUtc(agentConfiguration) == written && DateTime.UtcNow < deadline)
                    {
                        Thread.Sleep(10);
                    }
                }
            };
            var restarted = new ManualResetEventSlim();
            _automater.Restarted += (_, _) => restarted.Set();
            StartResult exitResult = null;
            var exited = new ManualResetEventSlim();
            _automater.Exited += (_, _) =>
            {
                exitResult ??= _automater.GetLastStartResult();
                exited.Set();
            };

            Assert.That(_automater.Start(false).HasError, Is.False);

            Assert.That(exited.Wait(TimeSpan.FromSeconds(30)), Is.True);
            Assert.That(held, Is.EqualTo(1));
            Assert.That(exitResult.ErrorCode, Is.EqualTo(ErrorCode.None));
            Assert.That(restarted.IsSet, Is.False);
            Assert.That(_automater.IsRunning(), Is.False);
        }

        // the first check of the reset window returns the first result, the later ones the second
        private class ResetWindowAutomater : IBAutomater
        {
            private readonly bool _withinReset;
            private readonly bool _withinResetLater;
            private int _checks;

            public ResetWindowAutomater(string gatewayDirectory, bool withinReset, bool withinResetLater)
                : base(gatewayDirectory, "1034", "user", "password", "paper", 4002, false)
            {
                _withinReset = withinReset;
                _withinResetLater = withinResetLater;
            }

            public int Checks => _checks;

            public override bool IsWithinScheduledServerResetTimes() => Interlocked.Increment(ref _checks) == 1 ? _withinReset : _withinResetLater;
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
