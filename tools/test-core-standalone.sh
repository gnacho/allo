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
$KT/bin/kotlinc -nowarn -Werror -cp $CP -d $OUT commonMain/kotlin/club/cloudless/allo/core commonTest/kotlin 2>&1
java -cp $OUT:$CP org.junit.runner.JUnitCore club.cloudless.allo.core.JsonTest club.cloudless.allo.core.ConnectionCodeTest club.cloudless.allo.core.RemindersTest club.cloudless.allo.core.VCardTest club.cloudless.allo.core.PrmSyncTest club.cloudless.allo.core.ContactSyncTest club.cloudless.allo.core.RecurParityTest club.cloudless.allo.core.DavXmlTest club.cloudless.allo.core.FeedTest club.cloudless.allo.core.CrmLocalRulesTest club.cloudless.allo.core.OrphansTest club.cloudless.allo.core.ImportTest club.cloudless.allo.core.PaletteTest club.cloudless.allo.core.SnoozeTest club.cloudless.allo.core.CallsTest club.cloudless.allo.core.ExportTest club.cloudless.allo.core.TitlesTest club.cloudless.allo.core.NamesTest club.cloudless.allo.core.ShareTest club.cloudless.allo.core.CadenceTest club.cloudless.allo.core.BackupTest club.cloudless.allo.core.DigestTest club.cloudless.allo.core.MirrorTest club.cloudless.allo.core.FileLayoutTest club.cloudless.allo.core.FileSyncTest club.cloudless.allo.core.TransportTest club.cloudless.allo.core.OutboxErrorsTest club.cloudless.allo.core.RejectedRowsStayTest club.cloudless.allo.core.UnsentEditSurvivesTest club.cloudless.allo.core.UnknownKindsTest club.cloudless.allo.core.EmptyListingTest club.cloudless.allo.core.EmptyContactListingTest club.cloudless.allo.core.CardBirthdayTest club.cloudless.allo.core.MissingBookTest club.cloudless.allo.core.FolderListingTest club.cloudless.allo.core.RhythmTest club.cloudless.allo.core.UpdatesTest club.cloudless.allo.core.CardPhotoTest club.cloudless.allo.core.GroupsTest club.cloudless.allo.core.SealedEnvelopeTest club.cloudless.allo.core.WidgetTest club.cloudless.allo.core.DuplicatesTest
