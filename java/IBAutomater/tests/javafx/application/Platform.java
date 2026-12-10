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

package javafx.application;

/**
 * Stands for the JavaFX platform the gateway brings, for a JDK without JavaFX
 */
public final class Platform {

    private static final String THREAD_NAME = "JavaFX Application Thread";

    public static void runLater(Runnable runnable) {
        new Thread(runnable, THREAD_NAME).start();
    }

    public static boolean isFxApplicationThread() {
        return Thread.currentThread().getName().equals(THREAD_NAME);
    }
}
