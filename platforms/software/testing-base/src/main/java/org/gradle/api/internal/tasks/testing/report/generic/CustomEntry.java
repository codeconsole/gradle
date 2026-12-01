/*
 * Copyright 2026 the original author or authors.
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

package org.gradle.api.internal.tasks.testing.report.generic;

import org.gradle.api.internal.DocumentationRegistry;
import org.gradle.api.tasks.testing.TestReportEntryContext;
import org.gradle.api.tasks.testing.TestReportEntryContribution;
import org.gradle.api.tasks.testing.TestReportEntryContributor;
import org.gradle.internal.html.SimpleHtmlWriter;
import org.gradle.internal.instantiation.InstanceFactory;
import org.gradle.reporting.ReportRenderer;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * A custom entry for an HTML test report.
 *
 * <p>
 * A new contributor is created for each call to {@link #rendererFor(TestReportEntryContext)}. All failures from the
 * contributor are reported with the entry name and contributor type.
 * </p>
 *
 * <p>
 * This is the boundary at which contributions are validated. Anything that uses a {@link Renderer} trusts the HTML it
 * writes.
 * </p>
 */
@NullMarked
public final class CustomEntry {
    private final String entryName;
    private final String contributorClassName;
    private final InstanceFactory<? extends TestReportEntryContributor<?>> contributorFactory;

    public CustomEntry(
        String entryName,
        String contributorClassName,
        InstanceFactory<? extends TestReportEntryContributor<?>> contributorFactory
    ) {
        this.entryName = entryName;
        this.contributorClassName = contributorClassName;
        this.contributorFactory = contributorFactory;
    }

    public String getContributorClassName() {
        return contributorClassName;
    }

    /**
     * Returns the renderer of this entry for a run of a test, or {@code null} if the entry should not be shown.
     */
    @Nullable
    public Renderer rendererFor(TestReportEntryContext context) {
        try {
            TestReportEntryContributor<?> contributor = contributorFactory.newInstance();
            TestReportEntryContribution contribution = contributor.contributionFor(context);
            if (contribution instanceof EmptyTestReportEntryContribution) {
                return null;
            }
            if (contribution instanceof HtmlTestReportEntryContribution) {
                return new Renderer((HtmlTestReportEntryContribution) contribution);
            }
            throw new IllegalStateException(String.format(
                "Unsupported contribution: %s. Contributions must be created with the static factory methods of %s.",
                contribution,
                TestReportEntryContribution.class.getName()
            ));
        } catch (Exception e) {
            throw createReportingFailure(e);
        }
    }

    private GenericHtmlReportGenerationException createReportingFailure(Exception cause) {
        GenericHtmlReportGenerationException failure = new GenericHtmlReportGenerationException(
            String.format("Could not render custom test report entry '%s' with %s.", entryName, contributorClassName),
            cause
        );
        failure.addResolution(new DocumentationRegistry().getDocumentationRecommendationFor(
            "information on custom test report entries",
            "test_reporting_api",
            "sec:custom_test_report_entries"
        ));
        return failure;
    }

    /**
     * Renders the entry for a run of a test. Writes the entry's shadow host and root template with the contributor's
     * HTML, checking that the HTML stays contained in it. Failures are rethrown with the entry name and contributor class.
     */
    public final class Renderer extends ReportRenderer<TestTreeModel, SimpleHtmlWriter> {
        private final HtmlTestReportEntryContribution content;

        private Renderer(HtmlTestReportEntryContribution content) {
            this.content = content;
        }

        public String getName() {
            return entryName;
        }

        @Override
        public void render(TestTreeModel model, SimpleHtmlWriter htmlWriter) {
            try {
                htmlWriter.startElement("div").attribute("class", "custom-entry");
                htmlWriter.startElement("template").attribute("shadowrootmode", "open");
                htmlWriter.writeRawMarkup(htmlOut -> {
                    try (ContainmentCheckingAppendable checkedOut = new ContainmentCheckingAppendable(htmlOut)) {
                        content.getWriter().writeHtml(checkedOut);
                    }
                });
                htmlWriter.endElement(); // template
                htmlWriter.endElement(); // div
            } catch (Exception e) {
                throw createReportingFailure(e);
            }
        }
    }
}
