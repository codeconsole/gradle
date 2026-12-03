/*
 * Copyright 2011 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.gradle.initialization;

import org.gradle.internal.scripts.ScriptResolutionResult;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

public class CompositeInitScriptFinder implements InitScriptFinder {
    private final List<InitScriptFinder> finders;

    public CompositeInitScriptFinder(InitScriptFinder...finders) {
        this.finders = Arrays.asList(finders);
    }

    /**
     * Returns the given init scripts, followed by the init scripts in the Gradle User Home and in the Gradle distribution.
     *
     * @param userInitScriptResolutionConsumer receives the resolution of the {@code init} script in the Gradle User Home
     */
    public static List<File> findAllInitScripts(
        List<File> initScripts,
        File gradleUserHomeDir,
        @Nullable File gradleHomeDir,
        Consumer<ScriptResolutionResult> userInitScriptResolutionConsumer
    ) {
        CompositeInitScriptFinder initScriptFinder = new CompositeInitScriptFinder(
            new UserHomeInitScriptFinder(gradleUserHomeDir, userInitScriptResolutionConsumer),
            new DistributionInitScriptFinder(gradleHomeDir)
        );

        List<File> scripts = new ArrayList<>(initScripts);
        initScriptFinder.findScripts(scripts);
        return Collections.unmodifiableList(scripts);
    }

    @Override
    public void findScripts(Collection<File> scripts) {
        for (InitScriptFinder finder : finders) {
            finder.findScripts(scripts);
        }
    }
}
