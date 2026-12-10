////////////////////////////////////////////////////////////////////////////////////////
// Copyright (c) 2023-2026 TNO and Contributors to the GitHub community
//
// This program and the accompanying materials are made available under the terms of the
// Eclipse Public License v2.0 which accompanies this distribution, and is available at
// https://spdx.org/licenses/EPL-2.0.html
//
// SPDX-License-Identifier: EPL-2.0
////////////////////////////////////////////////////////////////////////////////////////

package com.github.tno.synthml.transform.uml2cif;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.apache.commons.io.FilenameUtils;
import org.eclipse.escet.cif.io.CifWriter;
import org.eclipse.escet.cif.metamodel.cif.Specification;
import org.eclipse.escet.common.app.framework.AppEnv;
import org.eclipse.escet.common.java.PathPair;
import org.eclipse.uml2.uml.Activity;
import org.eclipse.uml2.uml.Model;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tno.synthml.transform.common.FileHelper;
import com.github.tno.synthml.transform.tests.common.RegressionTest;
import com.github.tno.synthml.transform.track.SynthesisChainTracking;
import com.github.tno.synthml.transform.track.UmlToCifTranslationPurpose;
import com.github.tno.synthml.transform.uml2cif.UmlToCifTranslator;
import com.github.tno.synthml.uml.profile.cif.CifContext;
import com.github.tno.synthml.uml.profile.cif.CifContextManager;
import com.google.common.base.Preconditions;
import com.google.common.base.Strings;

public class Uml2CifRegressionTest extends RegressionTest {
    public static final String INPUT_FILE_EXTENSION = "uml";

    public static final String OUTPUT_FILE_EXTENSION = "cif";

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
    protected void actTest(Path inputPath, Path outputPath) throws Exception {
        // Prepare output directory.
        String filePrefix = FilenameUtils.removeExtension(inputPath.getFileName().toString());
        Files.createDirectories(outputPath);

        // Load UML synthesis specification.
        Model umlModel = FileHelper.loadModel(inputPath.toString());
        FileHelper.normalizeIds(umlModel);
        CifContext context = new CifContextManager(umlModel).getGlobalContext();

        // Find and translate every abstract UML activity in the loaded UML model to a separate CIF specification.
        List<Activity> activities = context.getAllAbstractActivities();

        for (int i = 0; i < activities.size(); i++) {
            Activity activity = activities.get(i);
            Preconditions.checkArgument(!Strings.isNullOrEmpty(activity.getName()), "Expected activities to be named.");

            // Prepare the output path for translating the current UML activity.
            Path localOutputPath = outputPath.resolve(String.format("%d - %s", i + 1, activity.getName()));
            Files.createDirectories(localOutputPath);
            Path outputFilePath = localOutputPath.resolve(filePrefix + "." + OUTPUT_FILE_EXTENSION);

            // Translate the current UML activity to a CIF specification.
            Specification cifSpecification = new UmlToCifTranslator(context, activity,
                    UmlToCifTranslationPurpose.SYNTHESIS, new SynthesisChainTracking(activity), new ArrayList<>())
                            .translate();

            // Store the translated CIF specification.
            try {
                AppEnv.registerSimple();
                CifWriter.writeCifSpec(cifSpecification,
                        new PathPair(outputFilePath.toString(), outputFilePath.toAbsolutePath().toString()),
                        outputFilePath.toString());
            } finally {
                AppEnv.unregisterApplication();
            }
        }
    }
}
