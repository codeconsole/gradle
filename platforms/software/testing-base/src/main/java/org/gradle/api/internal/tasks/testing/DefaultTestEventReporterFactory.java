/*
 * Copyright 2024 the original author or authors.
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

package org.gradle.api.internal.tasks.testing;

import com.google.common.collect.ImmutableList;
import org.gradle.api.Action;
import org.gradle.api.file.Directory;
import org.gradle.api.internal.tasks.testing.logging.SimpleTestEventLogger;
import org.gradle.api.internal.tasks.testing.logging.TestEventProgressListener;
import org.gradle.api.internal.tasks.testing.report.generic.CustomEntry;
import org.gradle.api.internal.tasks.testing.report.generic.GenericHtmlTestReportGenerator;
import org.gradle.api.internal.tasks.testing.report.generic.GenericPageRenderer;
import org.gradle.api.internal.tasks.testing.results.TestExecutionResultsListener;
import org.gradle.api.internal.tasks.testing.results.TestListenerInternal;
import org.gradle.api.internal.tasks.testing.results.serializable.SerializableTestResult;
import org.gradle.api.internal.tasks.testing.results.serializable.SerializableTestResultStore;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.tasks.testing.GroupTestEventReporter;
import org.gradle.api.tasks.testing.TestEventReporterSpec;
import org.gradle.api.tasks.testing.TestReportEntryContributor;
import org.gradle.api.tasks.testing.TestReportEntryContributorParameters;
import org.gradle.internal.Cast;
import org.gradle.internal.UncheckedException;
import org.gradle.internal.event.ListenerBroadcast;
import org.gradle.internal.event.ListenerManager;
import org.gradle.internal.id.LongIdGenerator;
import org.gradle.internal.instantiation.InstanceFactory;
import org.gradle.internal.instantiation.InstantiatorFactory;
import org.gradle.internal.isolated.IsolationScheme;
import org.gradle.internal.isolation.IsolatableFactory;
import org.gradle.internal.logging.progress.ProgressLoggerFactory;
import org.gradle.internal.logging.text.StyledTextOutputFactory;
import org.gradle.internal.reflect.Instantiator;
import org.gradle.internal.service.ServiceLookup;
import org.gradle.internal.service.ServiceRegistry;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;

@NullMarked
public final class DefaultTestEventReporterFactory implements TestEventReporterFactoryInternal {

    private static final IsolationScheme<TestReportEntryContributor<?>, TestReportEntryContributorParameters> CONTRIBUTOR_ISOLATION_SCHEME = new IsolationScheme<>(
        Cast.uncheckedNonnullCast(TestReportEntryContributor.class),
        TestReportEntryContributorParameters.class,
        TestReportEntryContributorParameters.None.class
    );

    private final ListenerManager listenerManager;
    private final StyledTextOutputFactory textOutputFactory;
    private final ProgressLoggerFactory progressLoggerFactory;
    private final ObjectFactory objectFactory;
    private final InstantiatorFactory instantiatorFactory;
    private final IsolatableFactory isolatableFactory;
    private final ServiceRegistry services;
    private final Instantiator parametersInstantiator;
    private final SerializableTestResult.Codec resultCodec;

    @Inject
    public DefaultTestEventReporterFactory(
        ListenerManager listenerManager,
        StyledTextOutputFactory textOutputFactory,
        ProgressLoggerFactory progressLoggerFactory,
        ObjectFactory objectFactory,
        InstantiatorFactory instantiatorFactory,
        IsolatableFactory isolatableFactory,
        ServiceRegistry services,
        SerializableTestResult.Codec resultCodec
    ) {
        this.listenerManager = listenerManager;
        this.textOutputFactory = textOutputFactory;
        this.progressLoggerFactory = progressLoggerFactory;
        this.objectFactory = objectFactory;
        this.instantiatorFactory = instantiatorFactory;
        this.isolatableFactory = isolatableFactory;
        this.services = services;
        this.parametersInstantiator = instantiatorFactory.decorateScheme().withServices(services).instantiator();
        this.resultCodec = resultCodec;
    }

    @Override
    public GroupTestEventReporter createTestEventReporter(
        String rootName,
        Directory binaryResultsDirectory,
        Directory htmlReportDirectory,
        Action<? super TestEventReporterSpec> configureAction
    ) {
        DefaultTestEventReporterSpec spec = objectFactory.newInstance(DefaultTestEventReporterSpec.class, this);
        spec.getCloseThrowsOnTestFailures().convention(true);
        configureAction.execute(spec);
        boolean closeThrowsOnTestFailures = spec.getCloseThrowsOnTestFailures().get();
        List<CustomEntry> customEntries = ImmutableList.copyOf(spec.customEntries.values());

        ListenerBroadcast<TestListenerInternal> testListenerInternalBroadcaster = listenerManager.createAnonymousBroadcaster(TestListenerInternal.class);

        // Renders console output for the task
        testListenerInternalBroadcaster.add(new SimpleTestEventLogger(textOutputFactory));

        // Emits progress logger events
        testListenerInternalBroadcaster.add(new TestEventProgressListener(progressLoggerFactory));

        // The object factory only injects global services, and the generator needs build services
        GenericHtmlTestReportGenerator reportGenerator = instantiatorFactory.inject(services).newInstance(
            GenericHtmlTestReportGenerator.class,
            htmlReportDirectory.getAsFile().toPath(),
            customEntries
        );
        return createInternalTestEventReporter(
            id -> new DefaultTestSuiteDescriptor(id, rootName),
            binaryResultsDirectory,
            reportGenerator,
            testListenerInternalBroadcaster,
            0,
            closeThrowsOnTestFailures
        );
    }

    public abstract static class DefaultTestEventReporterSpec implements TestEventReporterSpec {
        private final DefaultTestEventReporterFactory factory;
        private final Map<String, CustomEntry> customEntries = new LinkedHashMap<>();

        @Inject
        public DefaultTestEventReporterSpec(DefaultTestEventReporterFactory factory) {
            this.factory = factory;
        }

        @Override
        public void htmlReportEntryContributor(
            String entryName,
            Class<? extends TestReportEntryContributor<TestReportEntryContributorParameters.None>> contributorType
        ) {
            htmlReportEntryContributor(entryName, contributorType, parameters -> {});
        }

        @Override
        public <P extends TestReportEntryContributorParameters> void htmlReportEntryContributor(
            String entryName,
            Class<? extends TestReportEntryContributor<P>> contributorType,
            Action<? super P> parameterAction
        ) {
            validateEntryName(entryName, contributorType);
            CustomEntry existing = customEntries.get(entryName);
            if (existing != null) {
                throw new IllegalArgumentException(
                    "Entry name '" + entryName + "' of test report entry contributor " + contributorType.getName()
                        + " is already used by test report entry contributor " + existing.getContributorClassName() + "."
                );
            }
            customEntries.put(entryName, createCustomEntry(entryName, contributorType, parameterAction));
        }

        private static void validateEntryName(String entryName, Class<?> contributorType) {
            if (entryName.isBlank()) {
                throw new IllegalArgumentException(
                    "Entry name of test report entry contributor " + contributorType.getName() + " must not be blank."
                );
            }
            if (Character.isWhitespace(entryName.charAt(0)) || Character.isWhitespace(entryName.charAt(entryName.length() - 1))) {
                throw new IllegalArgumentException(
                    "Entry name '" + entryName + "' of test report entry contributor " + contributorType.getName()
                        + " must not have leading or trailing whitespace."
                );
            }
            if (GenericPageRenderer.BUILT_IN_TAB_NAMES.contains(entryName)) {
                throw new IllegalArgumentException(
                    "Entry name '" + entryName + "' of test report entry contributor " + contributorType.getName()
                        + " is reserved for a built-in entry of the test report."
                );
            }
        }

        private <P extends TestReportEntryContributorParameters> CustomEntry createCustomEntry(
            String entryName,
            Class<? extends TestReportEntryContributor<P>> contributorType,
            Action<? super P> parameterAction
        ) {
            try {
                Class<P> parametersType = CONTRIBUTOR_ISOLATION_SCHEME.parameterTypeFor(Cast.uncheckedNonnullCast(contributorType));
                P parameters = CONTRIBUTOR_ISOLATION_SCHEME.instantiateParameters(parametersType, factory.parametersInstantiator::newInstance);
                parameterAction.execute(parameters);
                // Parameters without values don't need isolation
                P isolatedParameters = parameters instanceof TestReportEntryContributorParameters.None
                    ? parameters
                    : factory.isolatableFactory.isolate(parameters).isolate();
                ServiceLookup contributorServices = CONTRIBUTOR_ISOLATION_SCHEME.servicesForImplementation(
                    isolatedParameters,
                    factory.services,
                    Collections.emptySet()
                );
                InstanceFactory<? extends TestReportEntryContributor<P>> contributorFactory = factory.instantiatorFactory.injectScheme()
                    .withServices(contributorServices)
                    .forType(contributorType);
                return new CustomEntry(entryName, contributorType.getName(), contributorFactory);
            } catch (Exception e) {
                throw new TestReportEntryContributorRegistrationException(
                    String.format("Could not register test report entry contributor %s for entry '%s'.", contributorType.getName(), entryName),
                    e
                );
            }
        }
    }

    @Override
    public GroupTestEventReporterInternal createInternalTestEventReporter(
        LongFunction<TestDescriptorInternal> rootDescriptorFactory,
        Directory binaryResultsDirectory,
        @Nullable TestReportGenerator reportGenerator,
        ListenerBroadcast<TestListenerInternal> testListenerInternalBroadcaster,
        int diskSkipLevels,
        boolean closeThrowsOnTestFailures
    ) {
        // Record all emitted results to disk
        Path binaryResultsDir = binaryResultsDirectory.getAsFile().toPath();
        SerializableTestResultStore.Writer resultsSerializingListener;
        try {
            resultsSerializingListener = new SerializableTestResultStore(binaryResultsDir, resultCodec).openWriter(diskSkipLevels);
        } catch (IOException e) {
            throw UncheckedException.throwAsUncheckedException(e);
        }
        testListenerInternalBroadcaster.add(resultsSerializingListener);

        TestListenerInternal testListenerBroadcaster = testListenerInternalBroadcaster.getSource();
        TestExecutionResultsListener executionResultsListenerBroadcaster = listenerManager.getBroadcaster(TestExecutionResultsListener.class);

        return new LifecycleTrackingGroupTestEventReporter(new DefaultRootTestEventReporter(
            rootDescriptorFactory,
            testListenerBroadcaster,
            new LongIdGenerator(),
            binaryResultsDir,
            resultsSerializingListener,
            reportGenerator,
            executionResultsListenerBroadcaster,
            closeThrowsOnTestFailures
        ));
    }
}
