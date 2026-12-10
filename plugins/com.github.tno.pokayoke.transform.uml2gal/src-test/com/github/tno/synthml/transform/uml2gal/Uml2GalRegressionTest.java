////////////////////////////////////////////////////////////////////////////////////////
// Copyright (c) 2023-2026 TNO and Contributors to the GitHub community
//
// This program and the accompanying materials are made available under the terms of the
// Eclipse Public License v2.0 which accompanies this distribution, and is available at
// https://spdx.org/licenses/EPL-2.0.html
//
// SPDX-License-Identifier: EPL-2.0
////////////////////////////////////////////////////////////////////////////////////////

package com.github.tno.synthml.transform.uml2gal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.apache.commons.io.FilenameUtils;
import org.eclipse.core.runtime.CoreException;
import org.json.JSONException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tno.synthml.transform.tests.common.RegressionTest;
import com.github.tno.synthml.transform.uml2gal.Uml2GalTranslationHelper;

/** Regression tests for translating UML models to GAL specifications. */
public class Uml2GalRegressionTest extends RegressionTest {
    public static final String INPUT_FILE_EXTENSION = "uml";

    public static final String OUTPUT_FILE_EXTENSION = "gal";

    public static final String TRACE_FILE_EXTENSION = "json";

    public static final String REGRESSIONTESTS_NAME = "regressiontests";

    public static Stream<? extends Arguments> provideArguments() throws Exception {
        return RegressionTest.provideArguments(INPUT_FILE_EXTENSION, REGRESSIONTESTS_NAME);
    }

    @Override
    @ParameterizedTest
    @MethodSource("provideArguments")
    public void regressionTest(Path inputPath, Path expectedPath, Path outputPath, String message) throws Exception {
        super.regressionTest(inputPath, expectedPath, outputPath, message);
    }

    @Override
    protected void actTest(Path inputPath, Path outputPath) throws IOException, CoreException {
        try {
            String filePrefix = FilenameUtils.removeExtension(inputPath.getFileName().toString());
            Path galOutputFilePath = outputPath.resolve(filePrefix + "." + OUTPUT_FILE_EXTENSION);
            Files.createDirectories(outputPath);
            Uml2GalTranslationHelper.translateCifAnnotatedModel(inputPath.toString(), galOutputFilePath.toString(),
                    getTracePathFrom(galOutputFilePath).toString());
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    protected void verifyTest(Path expectedPath, Path outputPath, String message) throws IOException {
        super.verifyTest(expectedPath, outputPath, message);
    }

    @Override
    protected void tearDownTest(Path outputPath) throws IOException {
        super.tearDownTest(outputPath);
        super.tearDownTest(getTracePathFrom(outputPath));
    }

    private Path getTracePathFrom(Path outputPath) {
        String outputFilePrefix = FilenameUtils.removeExtension(outputPath.getFileName().toString());
        return outputPath.getParent().resolve(outputFilePrefix + "." + TRACE_FILE_EXTENSION);
    }
}
