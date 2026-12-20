#!/bin/sh
# Compiles the shared core and its tests with the standalone Kotlin compiler
# and runs them with JUnit 4, without Gradle. With Gradle, the same tests run
# with ./gradlew :shared:desktopTest.
set -e
KT=${KOTLINC_HOME:?set KOTLINC_HOME to an unpacked kotlin-compiler zip}
LIB=$KT/lib
CP=$LIB/kotlin-stdlib.jar:$LIB/kotlin-test.jar:$LIB/kotlin-test-junit.jar:${JUNIT_JAR:?path to junit-4.13.2.jar}:${HAMCREST_JAR:?path to hamcrest-core-1.3.jar}
OUT=${TMPDIR:-/tmp}/ocrm-core-out
rm -rf $OUT && mkdir -p $OUT
cd "$(dirname "$0")/../shared/src"
$KT/bin/kotlinc -nowarn -Werror -cp $CP -d $OUT commonMain/kotlin/dev/ocrm/core commonTest/kotlin 2>&1
java -cp $OUT:$CP org.junit.runner.JUnitCore dev.ocrm.core.JsonTest dev.ocrm.core.ConnectionCodeTest dev.ocrm.core.RemindersTest dev.ocrm.core.VCardTest dev.ocrm.core.PrmSyncTest dev.ocrm.core.ContactSyncTest dev.ocrm.core.RecurParityTest dev.ocrm.core.DavXmlTest dev.ocrm.core.FeedTest dev.ocrm.core.CrmLocalRulesTest dev.ocrm.core.OrphansTest dev.ocrm.core.ImportTest
