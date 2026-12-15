/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/
package org.pentaho.platform.plugin.services.importer;

import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.importexport.IImportHelper;
import org.pentaho.platform.api.scheduler2.ICronJobTrigger;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobRequest;
import org.pentaho.platform.api.scheduler2.IJobScheduleParam;
import org.pentaho.platform.api.scheduler2.IJobScheduleRequest;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.ISchedulerResource;
import org.pentaho.platform.api.scheduler2.ISimpleJobTrigger;
import org.pentaho.platform.api.scheduler2.JobState;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.plugin.services.importexport.ImportSession;
import org.pentaho.platform.plugin.services.messages.Messages;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerAction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ScheduleImportUtilTest {

  private IScheduler mockScheduler;
  private ISchedulerResource mockSchedulerResource;
  private IJobRequest mockJobRequest;
  private Log mockLogger;
  private IAuthorizationPolicy mockPolicy;

  /**
   * Resolved once from the bundle so that rewording the message cannot break the test for a non-functional reason.
   * <p>
   * The key lives in the {@code pentaho-platform} message bundle that backs {@code SolutionImportHandler.*}, not in
   * this repository, so {@link #restartFailedMessageResolves()} pins the resolution: {@code MessageUtil} degrades a
   * missing key to {@code !key!} instead of throwing, which would otherwise leave the restart-failure line
   * unreadable in the restore log while every assertion below still passed.
   */
  private static final String LINEAGE_ID = "lineage-123";
  private static final String RESTART_FAILED_KEY = "SolutionImportHandler.ERROR_0002_SCHEDULER_RESTART_FAILED";
  private static final String EXPECTED_RESTART_FAILED_MESSAGE =
    Messages.getInstance().getString( RESTART_FAILED_KEY );

  @Before
  public void setUp() {
    mockScheduler = mock( IScheduler.class );
    mockSchedulerResource = mock( ISchedulerResource.class );
    mockJobRequest = mock( IJobRequest.class );
    mockLogger = mock( Log.class );
    mockPolicy = mock( IAuthorizationPolicy.class );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( true );

    when( mockScheduler.createSchedulerResource() ).thenReturn( mockSchedulerResource );
    when( mockScheduler.createJobRequest() ).thenReturn( mockJobRequest );
    when( mockSchedulerResource.getJobsList() ).thenReturn( new ArrayList<>() );

    // Clear the import session before each test
    ImportSession.getSession().getImportedScheduleJobIds().clear();
  }

  private IImportHelper.ImportContext createImportContext( boolean performingRestore, boolean overwriteFile ) {
    return new IImportHelper.ImportContext() {
      @Override
      public Log getLogger() {
        return mockLogger;
      }

      @Override
      public boolean isPerformingRestore() {
        return performingRestore;
      }

      @Override
      public boolean isOverwriteFile() {
        return overwriteFile;
      }
    };
  }

  private void stubPentahoSystem( MockedStatic<PentahoSystem> pentahoSystemMock ) {
    pentahoSystemMock.when(
        () -> PentahoSystem.get( ArgumentMatchers.eq( IScheduler.class ), ArgumentMatchers.eq( "IScheduler2" ),
          ArgumentMatchers.isNull() ) )
      .thenReturn( mockScheduler );
    pentahoSystemMock.when( () -> PentahoSystem.get( IAuthorizationPolicy.class ) ).thenReturn( mockPolicy );
  }

  // ========== doImport tests ==========

  @Test
  public void testDoImport_emptyScheduleList() throws Exception {
    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( new ArrayList<>() );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Should not interact with scheduler at all
      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_nullScheduleList() throws Exception {
    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( null );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_successfulScheduleCreation() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      verify( mockScheduler ).pause();
      verify( mockSchedulerResource ).start();
      verify( mockSchedulerResource ).createJob( scheduleRequest );
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );
      Assert.assertTrue( ImportSession.getSession().getImportedScheduleJobIds().contains( "job-id-123" ) );
    }
  }

  @Test
  public void testDoImport_responseNotOk_logsError() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.INTERNAL_SERVER_ERROR.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "some error" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      verify( mockLogger ).error( ArgumentMatchers.argThat(
        ( String msg ) -> msg.contains( "TestJob" ) ) );
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_responseOkButEntityNull_doesNotAddToSession() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( null );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_restartsSchedulerWhenImportFails() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );
    RuntimeException importFailure = new RuntimeException( "session expired" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The import failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( importFailure, thrown );
      }

      verify( mockScheduler ).pause();
      verify( mockSchedulerResource ).start();
    }
  }

  /**
   * A failure to restart the scheduler must never replace the in-flight import failure. It is attached as a suppressed
   * exception instead.
   */
  @Test
  public void testDoImport_restartFailureDoesNotMaskImportFailure() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );
    RuntimeException importFailure = new RuntimeException( "session expired" );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The original import failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( importFailure, thrown );
        Assert.assertEquals( 1, thrown.getSuppressed().length );
        Assert.assertSame( restartFailure, thrown.getSuppressed()[ 0 ] );
      }

      verify( mockScheduler ).pause();
      verify( mockSchedulerResource ).start();
    }
  }

  @Test
  public void testDoImport_errorDuringImportIsNotCaught() throws Exception {
    // Errors can't be handled safely (even logging may fail under an OutOfMemoryError), so they propagate unchanged
    // and nothing else, including the scheduler restart, is attempted.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Error importError = new Error( "fatal" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importError );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The Error was expected to propagate" );
      } catch ( Error thrown ) {
        Assert.assertSame( importError, thrown );
        Assert.assertEquals( 0, thrown.getSuppressed().length );
      }

      verify( mockScheduler ).pause();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_errorDuringRestartIsNotCaught() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    RuntimeException importFailure = new RuntimeException( "session expired" );
    Error restartError = new Error( "fatal" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    doThrow( restartError ).when( mockSchedulerResource ).start();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The Error was expected to propagate" );
      } catch ( Error thrown ) {
        Assert.assertSame( restartError, thrown );
      }

      verify( mockLogger, never() ).error( ArgumentMatchers.eq( EXPECTED_RESTART_FAILED_MESSAGE ),
        ArgumentMatchers.any( Throwable.class ) );
    }
  }

  @Test
  public void testDoImport_restartFailureLoggingFailureDoesNotMaskImportFailure() throws Exception {
    // The import log can itself be unusable in exactly this failure sequence. Reporting the restart failure must
    // therefore never be able to throw out of the finally block and replace the in-flight import failure.
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );
    RuntimeException importFailure = new RuntimeException( "session expired" );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    RuntimeException loggingFailure = new RuntimeException( "restore log is closed" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();
    doThrow( loggingFailure ).when( mockLogger )
      .error( ArgumentMatchers.anyString(), ArgumentMatchers.any( Throwable.class ) );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The original import failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( importFailure, thrown );
        Assert.assertEquals( 1, thrown.getSuppressed().length );
        Assert.assertSame( restartFailure, thrown.getSuppressed()[ 0 ] );
        // The logging failure is attached to the restart failure rather than being allowed to escape.
        Assert.assertEquals( 1, restartFailure.getSuppressed().length );
        Assert.assertSame( loggingFailure, restartFailure.getSuppressed()[ 0 ] );
      }

      verify( mockScheduler ).pause();
      verify( mockSchedulerResource ).start();
    }
  }

  @Test
  public void restartFailedMessageResolves() throws Exception {
    // Guards the cross-repository dependency: the key is defined in pentaho-platform, so an unpublished or older
    // pentaho-platform-extensions jar would make ScheduleImportUtil log the raw key into the restore log.
    Assert.assertNotEquals( "!" + RESTART_FAILED_KEY + "!", EXPECTED_RESTART_FAILED_MESSAGE );
  }

  @Test
  public void testDoImport_successLoggingFailureDoesNotFailTheImport() throws Exception {
    // Only schedulerResource.start() belongs under the restart guard. If the restart succeeds and merely reporting it
    // fails, the import must still succeed and must not be reported as a scheduler restart failure.
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );
    doThrow( new RuntimeException( "restore log is closed" ) ).when( mockLogger )
      .debug( ArgumentMatchers.contains( "Successfully started the scheduler" ) );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      // Must not throw: the scheduler really was restarted.
      scheduleImportUtil.doImport( createImportContext( true, false ) );

      verify( mockScheduler ).pause();
      verify( mockSchedulerResource ).start();
      // The restart succeeded, so it must never be reported as a restart failure.
      verify( mockLogger, never() ).error( ArgumentMatchers.eq( EXPECTED_RESTART_FAILED_MESSAGE ),
        ArgumentMatchers.any( Throwable.class ) );
    }
  }

  @Test
  public void testDoImport_overwriteExistingJob_removesAndReCreates() throws Exception {
    String lineageId = "lineage-123";

    // Set up a schedule request with a lineage-id parameter
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );
    IJobScheduleParam param = mock( IJobScheduleParam.class );
    when( param.getName() ).thenReturn( "lineage-id" );
    when( param.getValue() ).thenReturn( lineageId );
    scheduleRequest.setJobParameters( Collections.singletonList( param ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    // Set up an existing job with the same lineage-id
    IJob existingJob = mock( IJob.class );
    Map<String, Object> existingJobParams = new HashMap<>();
    existingJobParams.put( "lineage-id", lineageId );
    when( existingJob.getJobParams() ).thenReturn( existingJobParams );
    when( existingJob.getJobId() ).thenReturn( "existing-job-id" );

    List<IJob> existingJobs = new ArrayList<>();
    existingJobs.add( existingJob );
    when( mockSchedulerResource.getJobsList() ).thenReturn( existingJobs );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "new-job-id" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      // overwriteFile = true
      IImportHelper.ImportContext ctx = createImportContext( false, true );
      scheduleImportUtil.doImport( ctx );

      // Should remove the existing job
      verify( mockJobRequest ).setJobId( "existing-job-id" );
      verify( mockSchedulerResource ).removeJob( mockJobRequest );
      // Should create the new job
      verify( mockSchedulerResource ).createJob( scheduleRequest );
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_existingJobNoOverwrite_skipsJob() throws Exception {
    String lineageId = "lineage-123";

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );
    IJobScheduleParam param = mock( IJobScheduleParam.class );
    when( param.getName() ).thenReturn( "lineage-id" );
    when( param.getValue() ).thenReturn( lineageId );
    scheduleRequest.setJobParameters( Collections.singletonList( param ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    // Existing job with matching lineage-id
    IJob existingJob = mock( IJob.class );
    Map<String, Object> existingJobParams = new HashMap<>();
    existingJobParams.put( "lineage-id", lineageId );
    when( existingJob.getJobParams() ).thenReturn( existingJobParams );

    List<IJob> existingJobs = new ArrayList<>();
    existingJobs.add( existingJob );
    when( mockSchedulerResource.getJobsList() ).thenReturn( existingJobs );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      // overwriteFile = false
      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Should NOT create a new job
      verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
      verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_failsToCreateSchedule_noSpace_logsError() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/scheduledTransform.ktr" );
    scheduleRequest.setOutputFile( "/home/admin/scheduledTransform*" );
    scheduleRequest.setJobName( "TestJob" );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    RuntimeException scheduleCreationFailure = new RuntimeException( "error creating schedule" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenThrow( scheduleCreationFailure );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      verify( mockLogger ).error( ArgumentMatchers.argThat(
        ( String msg ) -> msg.contains( "TestJob" ) ), ArgumentMatchers.same( scheduleCreationFailure ) );
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_failsWithSpace_retriesWithUnderscores() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/scheduled Transform.ktr" );
    scheduleRequest.setOutputFile( "/home/admin/scheduled Transform*" );
    scheduleRequest.setJobName( "TestJob" );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    // Capture the inputFile and outputFile at each invocation, since the object is mutated in-place
    List<String> capturedInputFiles = new ArrayList<>();
    List<String> capturedOutputFiles = new ArrayList<>();

    Response mockResponse = newResponse( Response.Status.OK, "job-id-retry" );

    // First call (with spaces) throws, second call (with underscores) succeeds.
    // Use an Answer to snapshot the file paths at each invocation time.
    final int[] callCount = { 0 };
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenAnswer( invocation -> {
        IJobScheduleRequest req = invocation.getArgument( 0 );
        capturedInputFiles.add( req.getInputFile() );
        capturedOutputFiles.add( req.getOutputFile() );
        if ( callCount[0]++ == 0 ) {
          throw new RuntimeException( "error creating schedule" );
        }
        return mockResponse;
      } );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Verify two calls were made
      Assert.assertEquals( 2, capturedInputFiles.size() );

      // First call should have the original paths with spaces
      Assert.assertEquals( "/home/admin/scheduled Transform.ktr", capturedInputFiles.get( 0 ) );
      Assert.assertEquals( "/home/admin/scheduled Transform*", capturedOutputFiles.get( 0 ) );

      // Second call should have spaces replaced with underscores
      Assert.assertEquals( "/home/admin/scheduled_Transform.ktr", capturedInputFiles.get( 1 ) );
      Assert.assertEquals( "/home/admin/scheduled_Transform*", capturedOutputFiles.get( 1 ) );

      // Job should have been imported successfully on retry
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );
      Assert.assertTrue( ImportSession.getSession().getImportedScheduleJobIds().contains( "job-id-retry" ) );
    }
  }

  // ========== Regression guards for the doImport refactoring (BISERVER-15532) ==========

  private static FakeJobScheduleRequest newScheduleRequest( String inputFile, String outputFile ) {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( inputFile );
    scheduleRequest.setOutputFile( outputFile );
    scheduleRequest.setJobName( "TestJob" );
    return scheduleRequest;
  }

  private static Response newResponse( Response.Status status, Object entity ) {
    Response response = mock( Response.class );
    when( response.getStatus() ).thenReturn( status.getStatusCode() );
    when( response.getEntity() ).thenReturn( entity );
    return response;
  }

  private static IJob newExistingJob( String jobId, String lineageId ) {
    IJob job = mock( IJob.class );
    Map<String, Object> jobParams = new HashMap<>();
    jobParams.put( "lineage-id", lineageId );
    when( job.getJobParams() ).thenReturn( jobParams );
    when( job.getJobId() ).thenReturn( jobId );
    return job;
  }

  private static void setLineageId( FakeJobScheduleRequest scheduleRequest ) {
    IJobScheduleParam param = mock( IJobScheduleParam.class );
    when( param.getName() ).thenReturn( "lineage-id" );
    when( param.getValue() ).thenReturn( LINEAGE_ID );
    scheduleRequest.setJobParameters( Collections.singletonList( param ) );
  }

  @Test
  public void testDoImport_restartFailureAfterSuccessfulImportIsLoggedAndPropagated() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The restart failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( restartFailure, thrown );
        Assert.assertEquals( 0, thrown.getSuppressed().length );
      }

      verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, restartFailure );
      verify( mockLogger, never() ).debug( "Successfully started the scheduler" );
      Assert.assertTrue( ImportSession.getSession().getImportedScheduleJobIds().contains( "job-id-123" ) );
    }
  }

  @Test
  public void testDoImport_loggerRethrowingTheRestartFailureDoesNotSelfSuppress() throws Exception {
    // A logger that rethrows the very exception it was given must not trigger restartFailure.addSuppressed(itself),
    // which would throw IllegalArgumentException and replace the restart failure.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();
    doThrow( restartFailure ).when( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, restartFailure );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The restart failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( restartFailure, thrown );
        Assert.assertEquals( 0, thrown.getSuppressed().length );
      }
    }
  }

  // ========== Scheduler restart guarantees ==========

  @Test
  public void testDoImport_pausedLoggingFailureStillRestartsTheScheduler() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    RuntimeException loggingFailure = new RuntimeException( "restore log is closed" );
    doThrow( loggingFailure ).when( mockLogger ).debug( "Successfully paused the scheduler" );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The logging failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( loggingFailure, thrown );
      }

      verify( mockScheduler ).pause();
      verify( mockSchedulerResource ).start();
    }
  }

  @Test
  public void testDoImport_pauseFailingAfterPausingStillRestartsTheScheduler() throws Exception {
    // EnterpriseQuartzScheduler.pause() persists the state after pausing, so it can fail once the scheduler is paused.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    RuntimeException pauseFailure = new RuntimeException( "failed to persist the scheduler state" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    doThrow( pauseFailure ).when( mockScheduler ).pause();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The pause failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( pauseFailure, thrown );
        Assert.assertEquals( 0, thrown.getSuppressed().length );
      }

      verify( mockScheduler ).start();
      verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
      verify( mockLogger ).debug( "Successfully started the scheduler" );
    }
  }

  @Test
  public void testDoImport_pauseFailureWithUnknownStatusUsesTheAuthorizedRestart() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    RuntimeException pauseFailure = new RuntimeException( "failed to persist the scheduler state" );
    doThrow( pauseFailure ).when( mockScheduler ).pause();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The pause failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( pauseFailure, thrown );
      }

      verify( mockSchedulerResource ).start();
    }
  }

  @Test
  public void testDoImport_unauthorizedCallerDoesNotResumeAnAdministratorPause() throws Exception {
    // A caller that may not schedule never pauses anything, so it must not restart anything either: a pause made by an
    // administrator meanwhile must stay in place.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( false );
    when( mockScheduler.getStatus() )
      .thenReturn( IScheduler.SchedulerStatus.RUNNING )
      .thenReturn( IScheduler.SchedulerStatus.PAUSED );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).pause();
      verify( mockScheduler, never() ).start();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_unauthorizedCallerFailureNeitherPausesNorRestarts() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    RuntimeException importFailure = new RuntimeException( "not allowed to schedule" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( false );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The import failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( importFailure, thrown );
      }

      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).pause();
      verify( mockScheduler, never() ).start();
      verify( mockSchedulerResource, never() ).start();
      // Nothing was paused, so the restore log must not claim the scheduler was paused or restarted.
      verify( mockLogger, never() ).debug( "Pausing the scheduler before the start of the restore process" );
      verify( mockLogger, never() ).debug( "Successfully paused the scheduler" );
      verify( mockLogger, never() ).debug( "Successfully started the scheduler" );
    }
  }

  @Test
  public void testDoImport_missingAuthorizationPolicyNeitherPausesNorRestarts() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );
      pentahoSystemMock.when( () -> PentahoSystem.get( IAuthorizationPolicy.class ) ).thenReturn( null );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).pause();
      verify( mockScheduler, never() ).start();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_failingAuthorizationCheckNeitherPausesNorRestarts() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenThrow( new IllegalStateException( "no authentication" ) );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).pause();
      verify( mockScheduler, never() ).start();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_authorizationIsCheckedBeforePausing() throws Exception {
    // Ownership of the pause is decided up front, so losing the authorization during the import (for example when a
    // restore's session expires) still lets the import restart the scheduler it paused.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( true ).thenReturn( false );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      InOrder inOrder = Mockito.inOrder( mockPolicy, mockSchedulerResource, mockScheduler );
      inOrder.verify( mockPolicy ).isAllowed( "org.pentaho.scheduler.manage" );
      inOrder.verify( mockScheduler ).pause();
      inOrder.verify( mockScheduler ).start();
      verify( mockPolicy, times( 1 ) ).isAllowed( SchedulerAction.NAME );
      verify( mockSchedulerResource, never() ).pause();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_authorizationGrantedAfterTheDecisionNeitherPausesNorRestarts() throws Exception {
    // The pause no longer goes through SchedulerResource.pause(), whose own authorization check could disagree with the
    // decision taken here and pause a scheduler this import would then not restart.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( false ).thenReturn( true );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockPolicy, times( 1 ) ).isAllowed( SchedulerAction.NAME );
      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).pause();
      verify( mockScheduler, never() ).start();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_authorizedImportOfAPausedSchedulerUsesTheAuthorizedRestart() throws Exception {
    // The scheduler was already paused before the import, so this import does not own the pause and keeps the
    // authorization-checked restart.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.PAUSED );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockScheduler ).pause();
      verify( mockScheduler, never() ).start();
      verify( mockSchedulerResource ).start();
    }
  }

  @Test
  public void testDoImport_checkedPauseFailureIsWrappedAndStillRestarts() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    SchedulerException pauseFailure = new SchedulerException( "quartz cannot enter standby" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    doThrow( pauseFailure ).when( mockScheduler ).pause();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The pause failure was expected" );
      } catch ( IllegalStateException thrown ) {
        Assert.assertSame( pauseFailure, thrown.getCause() );
      }

      verify( mockScheduler ).start();
      verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
    }
  }

  @Test
  public void testDoImport_runningSchedulerIsRestartedDirectlyAndVerified() throws Exception {
    // Restarting through IScheduler does not depend on the caller still being authorized to schedule.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( true, false ) );

      verify( mockScheduler ).pause();
      verify( mockScheduler ).start();
      verify( mockSchedulerResource, never() ).start();
      verify( mockLogger ).debug( "Successfully started the scheduler" );
    }
  }

  @Test
  public void testDoImport_restartThatLeavesTheSchedulerPausedIsReported() throws Exception {
    // Mirrors SchedulerService.start() skipping the restart: the call returns but the scheduler stays paused.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() )
      .thenReturn( IScheduler.SchedulerStatus.RUNNING )
      .thenReturn( IScheduler.SchedulerStatus.PAUSED );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "A scheduler left paused was expected to fail the import" );
      } catch ( IllegalStateException thrown ) {
        Assert.assertEquals( "The scheduler is PAUSED after being restarted", thrown.getMessage() );
        verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, thrown );
      }

      verify( mockLogger, never() ).debug( "Successfully started the scheduler" );
    }
  }

  @Test
  public void testDoImport_directRestartFailureIsAttachedToTheImportFailure() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    RuntimeException importFailure = new RuntimeException( "session expired" );
    SchedulerException startFailure = new SchedulerException( "quartz cannot start" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    doThrow( startFailure ).when( mockScheduler ).start();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The import failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( importFailure, thrown );
        Assert.assertEquals( 1, thrown.getSuppressed().length );
        Assert.assertSame( startFailure, thrown.getSuppressed()[ 0 ].getCause() );
      }

      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testDoImport_unknownSchedulerStatusFallsBackToTheAuthorizedRestart() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );
    when( mockScheduler.getStatus() ).thenThrow( new SchedulerException( "status unavailable" ) );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockSchedulerResource ).start();
      verify( mockScheduler, never() ).start();
    }
  }

  @Test
  public void testDoImport_sharedImportAndRestartFailureIsNotSelfSuppressed() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    RuntimeException sharedFailure = new RuntimeException( "session expired" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( sharedFailure );
    doThrow( sharedFailure ).when( mockSchedulerResource ).start();

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "The shared failure was expected" );
      } catch ( RuntimeException thrown ) {
        Assert.assertSame( sharedFailure, thrown );
        Assert.assertEquals( 0, thrown.getSuppressed().length );
      }

      verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, sharedFailure );
    }
  }

  @Test
  public void testDoImport_nullJobsList_createsJob() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    setLineageId( scheduleRequest );
    when( mockSchedulerResource.getJobsList() ).thenReturn( null );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, true ) );

      verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
      verify( mockSchedulerResource ).createJob( scheduleRequest );
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_requestWithoutLineageId_neverMatchesExistingJobs() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    IJob existingJob = newExistingJob( "existing-job-id", LINEAGE_ID );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, true ) );

      verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
      verify( mockSchedulerResource ).createJob( scheduleRequest );
    }
  }

  @Test
  public void testDoImport_differentLineageId_isNeitherRemovedNorSkipped() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    setLineageId( scheduleRequest );
    IJob existingJob = newExistingJob( "existing-job-id", "lineage-other" );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
      verify( mockSchedulerResource ).createJob( scheduleRequest );
    }
  }

  @Test
  public void testDoImport_overwriteDuringRestore_removesOnlyTheFirstMatchingJobAndLogsIt() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    setLineageId( scheduleRequest );
    IJob firstMatch = newExistingJob( "first-job-id", LINEAGE_ID );
    IJob secondMatch = newExistingJob( "second-job-id", LINEAGE_ID );
    List<IJob> existingJobs = new ArrayList<>();
    existingJobs.add( firstMatch );
    existingJobs.add( secondMatch );
    when( mockSchedulerResource.getJobsList() ).thenReturn( existingJobs );
    Response okResponse = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( okResponse );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( true, true ) );

      verify( mockJobRequest ).setJobId( "first-job-id" );
      verify( mockJobRequest, never() ).setJobId( "second-job-id" );
      verify( mockSchedulerResource ).removeJob( mockJobRequest );
      verify( mockLogger ).debug( ArgumentMatchers.contains( "already exists and overwrite flag is set to true" ) );
      verify( mockSchedulerResource ).createJob( scheduleRequest );
    }
  }

  @Test
  public void testDoImport_existingJobIsRemovedBeforeAnInvalidTriggerSkipsTheSchedule() throws Exception {
    // The overwrite removal happens before the trigger is validated, exactly as before the refactoring.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    setLineageId( scheduleRequest );
    SimpleJobTrigger invalidTrigger = new SimpleJobTrigger();
    invalidTrigger.setRepeatInterval( 0 );
    invalidTrigger.setRepeatCount( 0 );
    invalidTrigger.setUiPassParam( "SECONDS" );
    scheduleRequest.setSimpleJobTrigger( invalidTrigger );
    IJob existingJob = newExistingJob( "existing-job-id", LINEAGE_ID );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, true ) );

      verify( mockSchedulerResource ).removeJob( mockJobRequest );
      verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
    }
  }

  @Test
  public void testDoImport_responseNotOkWithoutEntity_logsErrorWithEmptyReason() throws Exception {
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    Response errorResponse = newResponse( Response.Status.INTERNAL_SERVER_ERROR, null );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( errorResponse );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockLogger ).error( Messages.getInstance()
        .getString( "SolutionImportHandler.ERROR_IMPORTING_SCHEDULE", "TestJob", "" ) );
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_spaceOnlyInOutputFile_retriesWithUnderscores() throws Exception {
    FakeJobScheduleRequest scheduleRequest =
      newScheduleRequest( "/home/admin/scheduledTransform.ktr", "/home/admin/scheduled Transform*" );
    Response okResponse = newResponse( Response.Status.OK, "job-id-retry" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) )
      .thenReturn( okResponse );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      Assert.assertEquals( "/home/admin/scheduled_Transform*", scheduleRequest.getOutputFile() );
      Assert.assertTrue( ImportSession.getSession().getImportedScheduleJobIds().contains( "job-id-retry" ) );
    }
  }

  @Test
  public void testDoImport_retryNotOk_isNeitherRecordedNorLogged() throws Exception {
    FakeJobScheduleRequest scheduleRequest =
      newScheduleRequest( "/home/admin/scheduled Transform.ktr", "/home/admin/scheduled Transform*" );
    Response errorResponse = newResponse( Response.Status.INTERNAL_SERVER_ERROR, "retry failed" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) )
      .thenReturn( errorResponse );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockSchedulerResource, times( 2 ) ).createJob( scheduleRequest );
      verify( mockLogger, never() ).error( ArgumentMatchers.anyString() );
      verify( mockLogger, never() ).error( ArgumentMatchers.anyString(), ArgumentMatchers.any( Throwable.class ) );
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_retryOkWithoutEntity_isNotRecorded() throws Exception {
    FakeJobScheduleRequest scheduleRequest =
      newScheduleRequest( "/home/admin/scheduled Transform.ktr", "/home/admin/scheduled Transform*" );
    Response okWithoutEntity = newResponse( Response.Status.OK, null );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) )
      .thenReturn( okWithoutEntity );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockSchedulerResource, times( 2 ) ).createJob( scheduleRequest );
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testDoImport_retryFails_logsTheRetryCauseAndContinues() throws Exception {
    FakeJobScheduleRequest failing =
      newScheduleRequest( "/home/admin/scheduled Transform.ktr", "/home/admin/scheduled Transform*" );
    FakeJobScheduleRequest next = newScheduleRequest( "/home/admin/next.prpt", "/home/admin/next.*" );
    next.setJobName( "NextJob" );
    RuntimeException retryFailure = new RuntimeException( "retry failed" );
    when( mockSchedulerResource.createJob( failing ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) )
      .thenThrow( retryFailure );
    Response okResponse = newResponse( Response.Status.OK, "next-job-id" );
    when( mockSchedulerResource.createJob( next ) ).thenReturn( okResponse );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( failing );
    scheduleList.add( next );
    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( true, false ) );

      verify( mockLogger ).error( Messages.getInstance().getString(
        "SolutionImportHandler.ERROR_0001_ERROR_CREATING_SCHEDULE", "[ TestJob ] cause [ retry failed ]" ),
        retryFailure );
      Assert.assertEquals( Collections.singletonList( "next-job-id" ),
        new ArrayList<>( ImportSession.getSession().getImportedScheduleJobIds() ) );
      verify( mockLogger ).info( Messages.getInstance()
        .getString( "SolutionImportHandler.INFO_SUCCESSFUL_SCHEDULE_IMPORT_COUNT", 1, 2 ) );
      verify( mockSchedulerResource ).start();
    }
  }

  @Test
  public void testDoImport_performingRestore_logsMessages() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "TestJob" );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "job-id-456" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      // performingRestore = true
      IImportHelper.ImportContext ctx = createImportContext( true, false );
      scheduleImportUtil.doImport( ctx );

      // Verify restore-related logging happened
      verify( mockLogger, Mockito.atLeastOnce() ).info( ArgumentMatchers.argThat(
        ( String msg ) -> msg != null && !msg.isEmpty() ) );
      verify( mockLogger, Mockito.atLeastOnce() ).debug( ArgumentMatchers.argThat(
        ( String msg ) -> msg.contains( "TestJob" ) || msg.contains( "scheduler" ) ) );
    }
  }

  // ========== convertFromPreTimeZoneTrigger integration tests ==========

  /**
   * Reproduces the FillAuditMartTime scenario from exportManifest.xml:
   * A pre-timezone trigger with uiPassParam=MINUTES but repeatInterval=10 (seconds).
   * The interval of 10 divided by 60 gives 0, which is invalid.
   * convertFromPreTimeZoneTrigger should detect this mismatch and force uiPassParam to SECONDS
   * so the job imports successfully.
   */
  @Test
  public void testDoImport_fillAuditMartTime_preTimeZoneTriggerCorrected() throws Exception {
    // Simulate the FillAuditMartTime schedule from exportManifest.xml:
    // uiPassParam=MINUTES, repeatInterval=10, no start date fields (all default to -1)
    SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
    simpleJobTrigger.setRepeatInterval( 10 );
    simpleJobTrigger.setRepeatCount( 0 );
    simpleJobTrigger.setUiPassParam( "MINUTES" );
    // startDay, startMonth, startYear, startHour, startMin all default to -1 (pre-timezone)

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/public/pentaho-operations-mart/update_audit_mart_data/FillAuditMartTime.xaction" );
    scheduleRequest.setOutputFile( "/home/admin/FillAuditMartTime.*" );
    scheduleRequest.setJobName( "FillAuditMartTime" );
    scheduleRequest.setJobState( JobState.PAUSED );
    scheduleRequest.setSimpleJobTrigger( simpleJobTrigger );

    IJobScheduleParam uiPassParamEntry = mock( IJobScheduleParam.class );
    when( uiPassParamEntry.getName() ).thenReturn( "uiPassParam" );
    when( uiPassParamEntry.getValue() ).thenReturn( "MINUTES" );

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "e770c5a5-ec94-44fc-967a-87e6ad85ce85" );

    List<IJobScheduleParam> params = new ArrayList<>();
    params.add( uiPassParamEntry );
    params.add( lineageParam );
    scheduleRequest.setJobParameters( params );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "fill-audit-mart-job-id" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, true );
      scheduleImportUtil.doImport( ctx );

      // The job should have been imported successfully
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );
      Assert.assertTrue(
        ImportSession.getSession().getImportedScheduleJobIds().contains( "fill-audit-mart-job-id" ) );

      // The trigger's uiPassParam should have been corrected from MINUTES to SECONDS
      // because 10 / 60 = 0, which is invalid
      ISimpleJobTrigger correctedTrigger = scheduleRequest.getSimpleJobTrigger();
      Assert.assertEquals( "SECONDS", correctedTrigger.getUiPassParam() );

      // A warning should have been logged about the mismatch
      verify( mockLogger, Mockito.atLeastOnce() ).warn( ArgumentMatchers.argThat(
        ( String msg ) -> msg.contains( "FillAuditMartTime" )
          && msg.contains( "repeat interval of [ 10 ]" )
          && msg.contains( "UiPassParam of [ MINUTES ]" )
          && msg.contains( "converted to be a SECONDS trigger" ) ) );
    }
  }

  /**
   * Verifies that a pre-timezone trigger with a valid interval/uiPassParam combination
   * (e.g. repeatInterval=1800 with MINUTES -> 1800/60 = 30, which is > 0)
   * is NOT forced to SECONDS — it passes through unchanged.
   */
  @Test
  public void testDoImport_preTimeZoneTrigger_validInterval_notCorrected() throws Exception {
    // Simulate the UpdateAuditData schedule: uiPassParam=MINUTES, repeatInterval=1800
    // 1800 / 60 = 30 which is valid, so no correction should be applied
    SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
    simpleJobTrigger.setRepeatInterval( 1800 );
    simpleJobTrigger.setRepeatCount( -1 );
    simpleJobTrigger.setUiPassParam( "MINUTES" );
    // All start fields default to -1 (pre-timezone)

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/public/pentaho-operations-mart/update_audit_mart_data/UpdateAuditData.xaction" );
    scheduleRequest.setOutputFile( "/home/admin/UpdateAuditData.*" );
    scheduleRequest.setJobName( "UpdateAuditData" );
    scheduleRequest.setJobState( JobState.PAUSED );
    scheduleRequest.setSimpleJobTrigger( simpleJobTrigger );

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "87bbfe7f-d126-48a5-8f8d-3e401667fbac" );
    scheduleRequest.setJobParameters( Collections.singletonList( lineageParam ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "update-audit-job-id" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( true, true );
      scheduleImportUtil.doImport( ctx );

      // The job should have been imported successfully
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );

      // The trigger's uiPassParam should remain MINUTES (1800/60=30 is valid)
      ISimpleJobTrigger correctedTrigger = scheduleRequest.getSimpleJobTrigger();
      Assert.assertEquals( "MINUTES", correctedTrigger.getUiPassParam() );

      // No warning should have been logged
      verify( mockLogger, never() ).warn( ArgumentMatchers.anyString() );
    }
  }

  /**
   * Verifies that a trigger with valid start date fields (post-timezone)
   * is NOT processed by convertFromPreTimeZoneTrigger at all.
   */
  @Test
  public void testDoImport_postTimeZoneTrigger_notModified() throws Exception {
    SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
    simpleJobTrigger.setRepeatInterval( 10 );
    simpleJobTrigger.setRepeatCount( 0 );
    simpleJobTrigger.setUiPassParam( "MINUTES" );
    // Set start fields to non-default values (post-timezone support)
    simpleJobTrigger.setStartDay( 23 );
    simpleJobTrigger.setStartMonth( 5 );
    simpleJobTrigger.setStartYear( 2023 );
    simpleJobTrigger.setStartHour( 10 );
    simpleJobTrigger.setStartMin( 59 );

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/public/pentaho-operations-mart/update_audit_mart_data/FillAuditMartTime.xaction" );
    scheduleRequest.setOutputFile( "/public/pentaho-operations-mart/generated_logs/FillAuditMartTime.*" );
    scheduleRequest.setJobName( "FillAuditMartTime" );
    scheduleRequest.setJobState( JobState.PAUSED );
    scheduleRequest.setSimpleJobTrigger( simpleJobTrigger );

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "297962bd-4bea-41e8-9e0b-e01c624a274b" );
    scheduleRequest.setJobParameters( Collections.singletonList( lineageParam ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "post-tz-job-id" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Job imported successfully
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );

      // uiPassParam should remain MINUTES — not corrected because this is a post-timezone trigger
      ISimpleJobTrigger resultTrigger = scheduleRequest.getSimpleJobTrigger();
      Assert.assertEquals( "MINUTES", resultTrigger.getUiPassParam() );

      // No warning logged
      verify( mockLogger, never() ).warn( ArgumentMatchers.anyString() );
    }
  }

  // ========== createSchedulerJob tests ==========

  /**
   * Verifies that when the job trigger is null (not a SimpleJobTrigger),
   * convertFromPreTimeZoneTrigger returns true and the job is imported normally.
   */
  @Test
  public void testDoImport_nullSimpleJobTrigger_importsSuccessfully() throws Exception {
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/test.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/test.*" );
    scheduleRequest.setJobName( "NullTriggerJob" );
    // simpleJobTrigger is null by default in FakeJobScheduleRequest

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "null-trigger-lineage" );
    scheduleRequest.setJobParameters( Collections.singletonList( lineageParam ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "null-trigger-job-id" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Job should still be imported — convertFromPreTimeZoneTrigger returns true for non-SimpleJobTrigger
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );
      Assert.assertTrue(
        ImportSession.getSession().getImportedScheduleJobIds().contains( "null-trigger-job-id" ) );
    }
  }

  /**
   * Verifies that a pre-timezone trigger with uiPassParam=RUN_ONCE and repeatInterval=0
   * is allowed through without any modification or error — RUN_ONCE triggers are valid
   * regardless of their interval value.
   */
  @Test
  public void testDoImport_preTimeZoneTrigger_runOnce_zeroInterval_importsSuccessfully() throws Exception {
    SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
    simpleJobTrigger.setRepeatInterval( 0 );
    simpleJobTrigger.setRepeatCount( 0 );
    simpleJobTrigger.setUiPassParam( "RUN_ONCE" );
    // All start fields default to -1 (pre-timezone)

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/runonce.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/runonce.*" );
    scheduleRequest.setJobName( "RunOnceJob" );
    scheduleRequest.setSimpleJobTrigger( simpleJobTrigger );

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "run-once-lineage" );
    scheduleRequest.setJobParameters( Collections.singletonList( lineageParam ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "run-once-job-id" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Job should be imported successfully — RUN_ONCE with interval=0 is valid
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );
      Assert.assertTrue(
        ImportSession.getSession().getImportedScheduleJobIds().contains( "run-once-job-id" ) );

      // uiPassParam should remain RUN_ONCE (unchanged)
      ISimpleJobTrigger resultTrigger = scheduleRequest.getSimpleJobTrigger();
      Assert.assertEquals( "RUN_ONCE", resultTrigger.getUiPassParam() );

      // No error or warning should have been logged
      verify( mockLogger, never() ).error( ArgumentMatchers.anyString() );
      verify( mockLogger, never() ).warn( ArgumentMatchers.anyString() );
    }
  }

  /**
   * Verifies that a pre-timezone trigger with repeatInterval <= 0 causes the job to be skipped
   * (convertFromPreTimeZoneTrigger returns false) and an error is logged.
   */
  @Test
  public void testDoImport_preTimeZoneTrigger_zeroInterval_skipsJob() throws Exception {
    SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
    simpleJobTrigger.setRepeatInterval( 0 );
    simpleJobTrigger.setRepeatCount( -1 );
    simpleJobTrigger.setUiPassParam( "MINUTES" );
    // All start fields default to -1 (pre-timezone)

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/badinterval.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/badinterval.*" );
    scheduleRequest.setJobName( "ZeroIntervalJob" );
    scheduleRequest.setSimpleJobTrigger( simpleJobTrigger );

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "zero-interval-lineage" );
    scheduleRequest.setJobParameters( Collections.singletonList( lineageParam ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Job should NOT be imported — interval <= 0 means the schedule is invalid
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
      verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
      // Error should have been logged mentioning the job name and the interval problem
      verify( mockLogger ).error( ArgumentMatchers.argThat(
        ( String msg ) -> msg.contains( "ZeroIntervalJob" ) ) );
    }
  }

  /**
   * Verifies that a pre-timezone trigger with null uiPassParam defaults to SECONDS
   * and the job imports successfully.
   */
  @Test
  public void testDoImport_preTimeZoneTrigger_nullUiPassParam_defaultsToSeconds() throws Exception {
    SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
    simpleJobTrigger.setRepeatInterval( 300 );
    simpleJobTrigger.setRepeatCount( -1 );
    simpleJobTrigger.setUiPassParam( null ); // null — should default to SECONDS
    // All start fields default to -1 (pre-timezone)

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/nullparam.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/nullparam.*" );
    scheduleRequest.setJobName( "NullUiPassParamJob" );
    scheduleRequest.setSimpleJobTrigger( simpleJobTrigger );

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "null-uipass-lineage" );
    scheduleRequest.setJobParameters( Collections.singletonList( lineageParam ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getStatus() ).thenReturn( Response.Status.OK.getStatusCode() );
    when( mockResponse.getEntity() ).thenReturn( "null-uipass-job-id" );
    when( mockSchedulerResource.createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) ) )
      .thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Job should be imported successfully
      Assert.assertEquals( 1, ImportSession.getSession().getImportedScheduleJobIds().size() );

      // uiPassParam should have been set to SECONDS
      ISimpleJobTrigger resultTrigger = scheduleRequest.getSimpleJobTrigger();
      Assert.assertEquals( "SECONDS", resultTrigger.getUiPassParam() );

      // Warning should have been logged about null uiPassParam, mentioning the job name
      verify( mockLogger, Mockito.atLeastOnce() ).warn( ArgumentMatchers.argThat(
        ( String msg ) -> msg.contains( "NullUiPassParamJob" )
          && msg.contains( "No UiPassParam set for job" )
          && msg.contains( "Defaulting it to SECONDS" ) ) );
    }
  }

  /**
   * Verifies that a pre-timezone trigger with an unrecognized/invalid uiPassParam value
   * causes calculateTriggerInterval to throw IllegalArgumentException, which results in
   * the job being skipped (not imported) and an error being logged.
   */
  @Test
  public void testDoImport_preTimeZoneTrigger_invalidUiPassParam_skipsJob() throws Exception {
    SimpleJobTrigger simpleJobTrigger = new SimpleJobTrigger();
    simpleJobTrigger.setRepeatInterval( 600 );
    simpleJobTrigger.setRepeatCount( -1 );
    simpleJobTrigger.setUiPassParam( "BOGUS_VALUE" ); // unrecognized value
    // All start fields default to -1 (pre-timezone)

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setInputFile( "/home/admin/invalidparam.prpt" );
    scheduleRequest.setOutputFile( "/home/admin/invalidparam.*" );
    scheduleRequest.setJobName( "InvalidUiPassParamJob" );
    scheduleRequest.setSimpleJobTrigger( simpleJobTrigger );

    IJobScheduleParam lineageParam = mock( IJobScheduleParam.class );
    when( lineageParam.getName() ).thenReturn( "lineage-id" );
    when( lineageParam.getValue() ).thenReturn( "invalid-uipass-lineage" );
    scheduleRequest.setJobParameters( Collections.singletonList( lineageParam ) );

    List<IJobScheduleRequest> scheduleList = new ArrayList<>();
    scheduleList.add( scheduleRequest );

    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil( scheduleList );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      IImportHelper.ImportContext ctx = createImportContext( false, false );
      scheduleImportUtil.doImport( ctx );

      // Job should NOT be imported — invalid uiPassParam causes the schedule to be skipped
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
      verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
      // Error should have been logged about the invalid trigger, mentioning the job name
      verify( mockLogger ).error( ArgumentMatchers.argThat(
        ( String msg ) -> msg.contains( "InvalidUiPassParamJob" )
          && msg.contains( "import bundle is invalid" )
          && msg.contains( "BOGUS_VALUE" ) ) );
    }
  }

  @Test
  public void testCreateSchedulerJob_normalState_doesNotPauseJob() throws Exception {
    ScheduleImportUtil scheduleImportUtil = new ScheduleImportUtil();

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setJobState( JobState.NORMAL );

    Response mockResponse = mock( Response.class );
    when( mockResponse.getEntity() ).thenReturn( "job-id-789" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      Response result = scheduleImportUtil.createSchedulerJob( mockSchedulerResource, scheduleRequest );

      Assert.assertEquals( mockResponse, result );
      verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
    }
  }

  @Test
  public void testCreateSchedulerJob_pausedState_pausesJob() throws Exception {
    ScheduleImportUtil scheduleImportUtil = new ScheduleImportUtil();

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setJobState( JobState.PAUSED );

    Response mockResponse = newResponse( Response.Status.OK, "job-id-paused" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      Response result = scheduleImportUtil.createSchedulerJob( mockSchedulerResource, scheduleRequest );

      Assert.assertEquals( mockResponse, result );
      verify( mockJobRequest ).setJobId( "job-id-paused" );
      verify( mockSchedulerResource ).pauseJob( mockJobRequest );
    }
  }

  @Test
  public void testCreateSchedulerJob_pausedState_failedCreation_doesNotPauseTheErrorMessage() throws Exception {
    // SchedulerResource.createJob() reports a failure as HTTP 500 with the error message as its entity.
    ScheduleImportUtil scheduleImportUtil = new ScheduleImportUtil();
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setJobState( JobState.PAUSED );
    Response errorResponse = newResponse( Response.Status.INTERNAL_SERVER_ERROR, "input file not found" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( errorResponse );

    Assert.assertSame( errorResponse, scheduleImportUtil.createSchedulerJob( mockSchedulerResource, scheduleRequest ) );
    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
  }

  @Test
  public void testDoImport_failedCreationOfAPausedScheduleReportsTheServerError() throws Exception {
    // The creation error must reach the import log instead of being replaced by a failure to pause a job whose id is
    // that error message.
    FakeJobScheduleRequest scheduleRequest = newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
    scheduleRequest.setJobState( JobState.PAUSED );
    Response errorResponse = newResponse( Response.Status.INTERNAL_SERVER_ERROR, "input file not found" );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( errorResponse );
    doThrow( new RuntimeException( "no job with that id" ) ).when( mockSchedulerResource )
      .pauseJob( ArgumentMatchers.any( IJobRequest.class ) );

    TestableScheduleImportUtil scheduleImportUtil =
      new TestableScheduleImportUtil( Collections.singletonList( scheduleRequest ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );

      scheduleImportUtil.doImport( createImportContext( false, false ) );

      verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
      verify( mockLogger ).error( Messages.getInstance()
        .getString( "SolutionImportHandler.ERROR_IMPORTING_SCHEDULE", "TestJob", "input file not found" ) );
      Assert.assertEquals( 0, ImportSession.getSession().getImportedScheduleJobIds().size() );
    }
  }

  @Test
  public void testCreateSchedulerJob_pausedState_nullScheduler_returnsNullWithoutPausing() throws Exception {
    ScheduleImportUtil scheduleImportUtil = new ScheduleImportUtil();
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setJobState( JobState.PAUSED );

    Assert.assertNull( scheduleImportUtil.createSchedulerJob( null, scheduleRequest ) );
  }

  @Test
  public void testCreateSchedulerJob_pausedState_responseWithoutEntity_doesNotPause() throws Exception {
    ScheduleImportUtil scheduleImportUtil = new ScheduleImportUtil();
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setJobState( JobState.PAUSED );
    Response mockResponse = mock( Response.class );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( mockResponse );

    Assert.assertSame( mockResponse, scheduleImportUtil.createSchedulerJob( mockSchedulerResource, scheduleRequest ) );
    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
  }

  @Test
  public void testCreateSchedulerJob_pausedState_nullResponse_doesNotPause() throws Exception {
    ScheduleImportUtil scheduleImportUtil = new ScheduleImportUtil();
    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setJobState( JobState.PAUSED );
    when( mockSchedulerResource.createJob( scheduleRequest ) ).thenReturn( null );

    Assert.assertNull( scheduleImportUtil.createSchedulerJob( mockSchedulerResource, scheduleRequest ) );
    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
  }

  @Test
  public void testDoImport_noSchedulerRegistered_failsBeforePausingAnything() throws Exception {
    TestableScheduleImportUtil scheduleImportUtil = new TestableScheduleImportUtil(
      Collections.singletonList( newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" ) ) );

    try ( MockedStatic<PentahoSystem> ignored = Mockito.mockStatic( PentahoSystem.class ) ) {
      // PentahoSystem.get(...) is not stubbed, so no scheduler is registered.
      IImportHelper.ImportContext ctx = createImportContext( true, false );
      try {
        scheduleImportUtil.doImport( ctx );
        Assert.fail( "A missing scheduler was expected to fail the import" );
      } catch ( NullPointerException thrown ) {
        Assert.assertEquals( "No IScheduler2 scheduler is registered", thrown.getMessage() );
      }

      verify( mockScheduler, never() ).pause();
      verify( mockSchedulerResource, never() ).start();
    }
  }

  @Test
  public void testCreateSchedulerJob_nullScheduler_returnsNull() throws Exception {
    ScheduleImportUtil scheduleImportUtil = new ScheduleImportUtil();

    FakeJobScheduleRequest scheduleRequest = new FakeJobScheduleRequest();
    scheduleRequest.setJobState( JobState.NORMAL );

    Response result = scheduleImportUtil.createSchedulerJob( null, scheduleRequest );

    Assert.assertNull( result );
  }

  // ========== Helper classes ==========

  /**
   * A testable subclass that overrides the protected {@code getScheduleList()} method
   * to return controlled test data, avoiding the need to mock the ImportSession singleton
   * or use Mockito.spy().
   */
  private static class TestableScheduleImportUtil extends ScheduleImportUtil {
    private final List<IJobScheduleRequest> scheduleList;

    TestableScheduleImportUtil( List<IJobScheduleRequest> scheduleList ) {
      this.scheduleList = scheduleList;
    }

    @Override
    protected List<IJobScheduleRequest> getScheduleList() {
      return scheduleList;
    }
  }

  private static class FakeJobScheduleRequest implements IJobScheduleRequest {
    private String jobId;
    private String jobName;
    private String inputFile;
    private String outputFile;
    private long duration;
    private JobState jobState = JobState.NORMAL;
    private String actionClass;
    private String timeZone;
    private ISimpleJobTrigger simpleJobTrigger;
    private ICronJobTrigger cronJobTrigger;
    private List<IJobScheduleParam> jobParameters = new ArrayList<>();
    private Map<String, String> pdiParameters;

    @Override
    public void setJobId( String jobId ) {
      this.jobId = jobId;
    }

    @Override
    public String getJobId() {
      return jobId;
    }

    @Override
    public void setJobName( String jobName ) {
      this.jobName = jobName;
    }

    @Override
    public String getJobName() {
      return jobName;
    }

    @Override
    public void setDuration( long duration ) {
      this.duration = duration;
    }

    @Override
    public long getDuration() {
      return duration;
    }

    @Override
    public void setJobState( JobState state ) {
      this.jobState = state;
    }

    @Override
    public JobState getJobState() {
      return jobState;
    }

    @Override
    public void setInputFile( String inputFilePath ) {
      this.inputFile = inputFilePath;
    }

    @Override
    public String getInputFile() {
      return inputFile;
    }

    @Override
    public void setOutputFile( String outputFilePath ) {
      this.outputFile = outputFilePath;
    }

    @Override
    public String getOutputFile() {
      return outputFile;
    }

    @Override
    public Map<String, String> getPdiParameters() {
      return pdiParameters;
    }

    @Override
    public void setPdiParameters( Map<String, String> stringStringHashMap ) {
      this.pdiParameters = stringStringHashMap;
    }

    @Override
    public void setActionClass( String value ) {
      this.actionClass = value;
    }

    @Override
    public String getActionClass() {
      return actionClass;
    }

    @Override
    public void setTimeZone( String value ) {
      this.timeZone = value;
    }

    @Override
    public String getTimeZone() {
      return timeZone;
    }

    @Override
    public void setSimpleJobTrigger( ISimpleJobTrigger jobTrigger ) {
      this.simpleJobTrigger = jobTrigger;
    }

    @Override
    public ISimpleJobTrigger getSimpleJobTrigger() {
      return simpleJobTrigger;
    }

    @Override
    public void setCronJobTrigger( ICronJobTrigger cron ) {
      this.cronJobTrigger = cron;
    }

    @Override
    public ICronJobTrigger getCronJobTrigger() {
      return cronJobTrigger;
    }

    @Override
    public List<IJobScheduleParam> getJobParameters() {
      return jobParameters;
    }

    @Override
    public void setJobParameters( List<IJobScheduleParam> parameters ) {
      this.jobParameters = parameters;
    }
  }
}
