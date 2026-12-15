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
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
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
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.plugin.services.importexport.ImportSession;
import org.pentaho.platform.plugin.services.importexport.exportManifest.ExportManifest;
import org.pentaho.platform.plugin.services.messages.Messages;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerAction;

import java.util.ArrayList;
import java.util.Arrays;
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

/**
 * BISERVER-15532: scheduler restart guarantees and schedule-import behavior on the pre-timezone branch.
 */
public class ScheduleImportUtilTest {
  private static final String LINEAGE_ID = "lineage-123";
  private static final String RESTART_FAILED_KEY = "SolutionImportHandler.ERROR_0002_SCHEDULER_RESTART_FAILED";
  private static final String EXPECTED_RESTART_FAILED_MESSAGE =
    Messages.getInstance().getString( RESTART_FAILED_KEY );

  private IScheduler mockScheduler;
  private ISchedulerResource mockSchedulerResource;
  private IJobRequest mockJobRequest;
  private Log mockLogger;
  private IAuthorizationPolicy mockPolicy;
  private SolutionImportHandler importHandler;
  private ExportManifest manifest;
  private ScheduleImportUtil scheduleImportUtil;

  @Before
  public void setUp() {
    mockScheduler = mock( IScheduler.class );
    mockSchedulerResource = mock( ISchedulerResource.class );
    mockJobRequest = mock( IJobRequest.class );
    mockLogger = mock( Log.class );
    mockPolicy = mock( IAuthorizationPolicy.class );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( true );
    importHandler = mock( SolutionImportHandler.class );
    ImportSession importSession = mock( ImportSession.class );
    manifest = mock( ExportManifest.class );
    scheduleImportUtil = new ScheduleImportUtil();

    when( mockScheduler.createSchedulerResource() ).thenReturn( mockSchedulerResource );
    when( mockScheduler.createJobRequest() ).thenReturn( mockJobRequest );
    when( mockSchedulerResource.getJobsList() ).thenReturn( new ArrayList<>() );
    when( importHandler.getImportSession() ).thenReturn( importSession );
    when( importSession.getManifest() ).thenReturn( manifest );
    when( importHandler.getLogger() ).thenReturn( mockLogger );
    when( manifest.getScheduleList() ).thenReturn( Collections.emptyList() );
    importHandler.overwriteFile = false;
    ImportSession.getSession().getImportedScheduleJobIds().clear();
  }

  @After
  public void tearDown() {
    // Recording uses the static session, not the mocked session supplying the manifest.
    ImportSession.getSession().getImportedScheduleJobIds().clear();
  }

  private void stubPentahoSystem( MockedStatic<PentahoSystem> pentahoSystemMock ) {
    pentahoSystemMock.when( () -> PentahoSystem.get( IScheduler.class, "IScheduler2", null ) )
      .thenReturn( mockScheduler );
    pentahoSystemMock.when( () -> PentahoSystem.get( IAuthorizationPolicy.class ) ).thenReturn( mockPolicy );
  }

  private void doImport( boolean performingRestore, boolean overwriteFile,
                         List<IJobScheduleRequest> schedules ) throws Exception {
    when( importHandler.isPerformingRestore() ).thenReturn( performingRestore );
    importHandler.overwriteFile = overwriteFile;
    when( manifest.getScheduleList() ).thenReturn( schedules );
    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );
      scheduleImportUtil.doImport( importHandler );
    }
  }

  private void doImport( boolean performingRestore, boolean overwriteFile,
                         IJobScheduleRequest schedule ) throws Exception {
    doImport( performingRestore, overwriteFile, Collections.singletonList( schedule ) );
  }

  private static FakeJobScheduleRequest newScheduleRequest() {
    return newScheduleRequest( "/home/admin/test.prpt", "/home/admin/test.*" );
  }

  private static FakeJobScheduleRequest newScheduleRequest( String inputFile, String outputFile ) {
    FakeJobScheduleRequest request = new FakeJobScheduleRequest();
    request.setInputFile( inputFile );
    request.setOutputFile( outputFile );
    request.setJobName( "TestJob" );
    return request;
  }

  private static Response newResponse( Response.Status status, Object entity ) {
    Response response = mock( Response.class );
    when( response.getStatus() ).thenReturn( status.getStatusCode() );
    when( response.getEntity() ).thenReturn( entity );
    return response;
  }

  private void stubSuccessfulCreation( IJobScheduleRequest request, String jobId ) {
    Response response = newResponse( Response.Status.OK, jobId );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( response );
  }

  private static IJob newExistingJob( String jobId, String lineageId ) {
    IJob job = mock( IJob.class );
    Map<String, Object> params = new HashMap<>();
    params.put( "lineage-id", lineageId );
    when( job.getJobParams() ).thenReturn( params );
    when( job.getJobId() ).thenReturn( jobId );
    return job;
  }

  private static void setLineageId( FakeJobScheduleRequest request ) {
    IJobScheduleParam param = mock( IJobScheduleParam.class );
    when( param.getName() ).thenReturn( "lineage-id" );
    when( param.getValue() ).thenReturn( LINEAGE_ID );
    request.setJobParameters( Collections.singletonList( param ) );
  }

  private static void assertImportedIds( String... jobIds ) {
    Assert.assertEquals( Arrays.asList( jobIds ), ImportSession.getSession().getImportedScheduleJobIds() );
  }

  @Test
  public void testDoImportEmptyScheduleList() throws Exception {
    doImport( false, false, Collections.emptyList() );

    Mockito.verifyNoInteractions( mockScheduler, mockSchedulerResource );
    assertImportedIds();
  }

  @Test
  public void testDoImportNullScheduleList() throws Exception {
    doImport( false, false, (List<IJobScheduleRequest>) null );

    Mockito.verifyNoInteractions( mockScheduler, mockSchedulerResource );
    assertImportedIds();
  }

  @Test
  public void testDoImportSuccessfulScheduleCreation() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );

    doImport( false, false, request );

    InOrder order = Mockito.inOrder( mockScheduler, mockSchedulerResource );
    order.verify( mockScheduler ).pause();
    order.verify( mockSchedulerResource ).createJob( request );
    order.verify( mockSchedulerResource ).start();
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportResponseNotOkLogsError() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    Response response = newResponse( Response.Status.INTERNAL_SERVER_ERROR, "some error" );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( response );

    doImport( false, false, request );

    verify( mockLogger ).error( Messages.getInstance()
      .getString( "SolutionImportHandler.ERROR_IMPORTING_SCHEDULE", "TestJob", "some error" ) );
    verify( mockSchedulerResource ).start();
    assertImportedIds();
  }

  @Test
  public void testDoImportResponseOkButEntityNullDoesNotAddToSession() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, null );

    doImport( false, false, request );

    verify( mockSchedulerResource ).createJob( request );
    verify( mockSchedulerResource ).start();
    assertImportedIds();
  }

  @Test
  public void testDoImportRestartsSchedulerWhenImportFails() throws Exception {
    RuntimeException importFailure = new RuntimeException( "session expired" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The import failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( importFailure, thrown );
    }

    verify( mockScheduler ).pause();
    verify( mockSchedulerResource ).start();
  }

  @Test
  public void testDoImportRestartFailureDoesNotMaskImportFailure() throws Exception {
    RuntimeException importFailure = new RuntimeException( "session expired" );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The original import failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( importFailure, thrown );
      Assert.assertArrayEquals( new Throwable[] { restartFailure }, thrown.getSuppressed() );
    }

    verify( mockScheduler ).pause();
    verify( mockSchedulerResource ).start();
    verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, restartFailure );
  }

  @Test
  public void testDoImportErrorDuringImportIsNotCaught() throws Exception {
    Error importError = new Error( "fatal" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importError );

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The Error was expected to propagate" );
    } catch ( Error thrown ) {
      Assert.assertSame( importError, thrown );
      Assert.assertEquals( 0, thrown.getSuppressed().length );
    }

    verify( mockScheduler ).pause();
    verify( mockSchedulerResource, never() ).start();
    verify( mockScheduler, never() ).start();
  }

  @Test
  public void testDoImportErrorDuringRestartIsNotCaught() throws Exception {
    RuntimeException importFailure = new RuntimeException( "session expired" );
    Error restartError = new Error( "fatal" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    doThrow( restartError ).when( mockSchedulerResource ).start();

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The Error was expected to propagate" );
    } catch ( Error thrown ) {
      Assert.assertSame( restartError, thrown );
    }

    verify( mockLogger, never() ).error( ArgumentMatchers.eq( EXPECTED_RESTART_FAILED_MESSAGE ),
      ArgumentMatchers.any( Throwable.class ) );
  }

  @Test
  public void testDoImportRestartFailureLoggingFailureDoesNotMaskImportFailure() throws Exception {
    RuntimeException importFailure = new RuntimeException( "session expired" );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    RuntimeException loggingFailure = new RuntimeException( "restore log is closed" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();
    doThrow( loggingFailure ).when( mockLogger )
      .error( ArgumentMatchers.anyString(), ArgumentMatchers.any( Throwable.class ) );

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The original import failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( importFailure, thrown );
      Assert.assertArrayEquals( new Throwable[] { restartFailure }, thrown.getSuppressed() );
      Assert.assertArrayEquals( new Throwable[] { loggingFailure }, restartFailure.getSuppressed() );
    }

    verify( mockScheduler ).pause();
    verify( mockSchedulerResource ).start();
  }

  @Test
  public void restartFailedMessageResolves() {
    // The restart message is supplied by the platform dependency, not this repository.
    Assert.assertNotEquals( "!" + RESTART_FAILED_KEY + "!", EXPECTED_RESTART_FAILED_MESSAGE );
  }

  @Test
  public void testDoImportSuccessLoggingFailureDoesNotFailTheImport() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    doThrow( new RuntimeException( "restore log is closed" ) ).when( mockLogger )
      .debug( "Successfully started the scheduler" );

    doImport( true, false, request );

    verify( mockScheduler ).pause();
    verify( mockSchedulerResource ).start();
    verify( mockLogger, never() ).error( ArgumentMatchers.eq( EXPECTED_RESTART_FAILED_MESSAGE ),
      ArgumentMatchers.any( Throwable.class ) );
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportOverwriteExistingJobRemovesAndReCreates() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    setLineageId( request );
    IJob existingJob = newExistingJob( "existing-job-id", LINEAGE_ID );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );
    stubSuccessfulCreation( request, "new-job-id" );

    doImport( false, true, request );

    verify( mockJobRequest ).setJobId( "existing-job-id" );
    InOrder order = Mockito.inOrder( mockSchedulerResource );
    order.verify( mockSchedulerResource ).removeJob( mockJobRequest );
    order.verify( mockSchedulerResource ).createJob( request );
    assertImportedIds( "new-job-id" );
  }

  @Test
  public void testDoImportExistingJobNoOverwriteSkipsJob() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    setLineageId( request );
    IJob existingJob = newExistingJob( "existing-job-id", LINEAGE_ID );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );

    doImport( false, false, request );

    verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
    verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
    verify( mockLogger ).info( Messages.getInstance()
      .getString( "DefaultImportHandler.ERROR_0009_OVERWRITE_CONTENT", request.toString() ) );
    verify( mockSchedulerResource ).start();
    assertImportedIds();
  }

  @Test
  public void testDoImportFailsToCreateScheduleNoSpaceLogsError() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    RuntimeException failure = new RuntimeException( "error creating schedule" );
    when( mockSchedulerResource.createJob( request ) ).thenThrow( failure );

    doImport( false, false, request );

    verify( mockLogger ).error( ArgumentMatchers.argThat( (String message) -> message.contains( "TestJob" ) ),
      ArgumentMatchers.same( failure ) );
    verify( mockSchedulerResource ).createJob( request );
    verify( mockSchedulerResource ).start();
    assertImportedIds();
  }

  @Test
  public void testDoImportFailsWithSpaceRetriesWithUnderscores() throws Exception {
    FakeJobScheduleRequest request =
      newScheduleRequest( "/home/admin/scheduled Transform.ktr", "/home/admin/scheduled Transform*" );
    List<String> inputs = new ArrayList<>();
    List<String> outputs = new ArrayList<>();
    Response response = newResponse( Response.Status.OK, "job-id-retry" );
    when( mockSchedulerResource.createJob( request ) ).thenAnswer( invocation -> {
      IJobScheduleRequest current = invocation.getArgument( 0 );
      inputs.add( current.getInputFile() );
      outputs.add( current.getOutputFile() );
      if ( inputs.size() == 1 ) {
        throw new RuntimeException( "error creating schedule" );
      }
      return response;
    } );

    doImport( false, false, request );

    Assert.assertEquals( Arrays.asList( "/home/admin/scheduled Transform.ktr",
      "/home/admin/scheduled_Transform.ktr" ), inputs );
    Assert.assertEquals( Arrays.asList( "/home/admin/scheduled Transform*",
      "/home/admin/scheduled_Transform*" ), outputs );
    verify( mockSchedulerResource, times( 2 ) ).createJob( request );
    assertImportedIds( "job-id-retry" );
  }

  @Test
  public void testDoImportRestartFailureAfterSuccessfulImportIsLoggedAndPropagated() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();

    try {
      doImport( true, false, request );
      Assert.fail( "The restart failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( restartFailure, thrown );
      Assert.assertEquals( 0, thrown.getSuppressed().length );
    }

    verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, restartFailure );
    verify( mockLogger, never() ).debug( "Successfully started the scheduler" );
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportLoggerRethrowingTheRestartFailureDoesNotSelfSuppress() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    RuntimeException restartFailure = new RuntimeException( "scheduler cannot be restarted" );
    doThrow( restartFailure ).when( mockSchedulerResource ).start();
    doThrow( restartFailure ).when( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, restartFailure );

    try {
      doImport( true, false, request );
      Assert.fail( "The restart failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( restartFailure, thrown );
      Assert.assertEquals( 0, thrown.getSuppressed().length );
    }

    verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, restartFailure );
  }

  @Test
  public void testDoImportPausedLoggingFailureStillRestartsTheScheduler() throws Exception {
    RuntimeException loggingFailure = new RuntimeException( "restore log is closed" );
    doThrow( loggingFailure ).when( mockLogger ).debug( "Successfully paused the scheduler" );

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The logging failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( loggingFailure, thrown );
    }

    verify( mockScheduler ).pause();
    verify( mockSchedulerResource ).start();
  }

  @Test
  public void testDoImportPauseFailingAfterPausingStillRestartsTheScheduler() throws Exception {
    RuntimeException pauseFailure = new RuntimeException( "failed to persist the scheduler state" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    doThrow( pauseFailure ).when( mockScheduler ).pause();

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The pause failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( pauseFailure, thrown );
      Assert.assertEquals( 0, thrown.getSuppressed().length );
    }

    verify( mockScheduler ).start();
    verify( mockSchedulerResource, never() ).start();
    verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
    verify( mockLogger ).debug( "Successfully started the scheduler" );
  }

  @Test
  public void testDoImportPauseFailureWithUnknownStatusUsesTheAuthorizedRestart() throws Exception {
    RuntimeException pauseFailure = new RuntimeException( "failed to persist the scheduler state" );
    doThrow( pauseFailure ).when( mockScheduler ).pause();

    try {
      doImport( false, false, newScheduleRequest() );
      Assert.fail( "The pause failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( pauseFailure, thrown );
    }

    verify( mockSchedulerResource ).start();
    verify( mockScheduler, never() ).start();
  }

  @Test
  public void testDoImportUnauthorizedCallerDoesNotResumeAnAdministratorPause() throws Exception {
    // A caller that may not schedule never pauses anything, so it must not restart anything either: a pause made by an
    // administrator meanwhile must stay in place.
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( false );
    when( mockScheduler.getStatus() )
      .thenReturn( IScheduler.SchedulerStatus.RUNNING )
      .thenReturn( IScheduler.SchedulerStatus.PAUSED );

    doImport( false, false, request );

    verify( mockScheduler, never() ).pause();
    verify( mockSchedulerResource, never() ).pause();
    verify( mockScheduler, never() ).start();
    verify( mockSchedulerResource, never() ).start();
  }

  @Test
  public void testDoImportUnauthorizedCallerFailureNeitherPausesNorRestarts() throws Exception {
    RuntimeException importFailure = new RuntimeException( "not allowed to schedule" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( false );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );

    try {
      doImport( true, false, newScheduleRequest() );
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

  @Test
  public void testDoImportMissingAuthorizationPolicyNeitherPausesNorRestarts() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    when( manifest.getScheduleList() ).thenReturn( Collections.singletonList( request ) );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );
      pentahoSystemMock.when( () -> PentahoSystem.get( IAuthorizationPolicy.class ) ).thenReturn( null );
      scheduleImportUtil.doImport( importHandler );
    }

    verify( mockScheduler, never() ).pause();
    verify( mockSchedulerResource, never() ).pause();
    verify( mockScheduler, never() ).start();
    verify( mockSchedulerResource, never() ).start();
  }

  @Test
  public void testDoImportFailingAuthorizationCheckNeitherPausesNorRestarts() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenThrow( new IllegalStateException( "no authentication" ) );

    doImport( false, false, request );

    verify( mockScheduler, never() ).pause();
    verify( mockSchedulerResource, never() ).pause();
    verify( mockScheduler, never() ).start();
    verify( mockSchedulerResource, never() ).start();
  }

  @Test
  public void testDoImportAuthorizationIsCheckedBeforePausing() throws Exception {
    // Ownership of the pause is decided up front, so losing the authorization during the import (for example when a
    // restore's session expires) still lets the import restart the scheduler it paused.
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( true ).thenReturn( false );

    doImport( false, false, request );

    InOrder order = Mockito.inOrder( mockPolicy, mockScheduler );
    order.verify( mockPolicy ).isAllowed( "org.pentaho.scheduler.manage" );
    order.verify( mockScheduler ).pause();
    order.verify( mockScheduler ).start();
    verify( mockPolicy, times( 1 ) ).isAllowed( SchedulerAction.NAME );
    verify( mockSchedulerResource, never() ).pause();
    verify( mockSchedulerResource, never() ).start();
  }

  @Test
  public void testDoImportAuthorizationGrantedAfterTheDecisionNeitherPausesNorRestarts() throws Exception {
    // The pause no longer goes through SchedulerResource.pause(), whose own authorization check could disagree with the
    // decision taken here and pause a scheduler this import would then not restart.
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    when( mockPolicy.isAllowed( SchedulerAction.NAME ) ).thenReturn( false ).thenReturn( true );

    doImport( false, false, request );

    verify( mockPolicy, times( 1 ) ).isAllowed( SchedulerAction.NAME );
    verify( mockScheduler, never() ).pause();
    verify( mockSchedulerResource, never() ).pause();
    verify( mockScheduler, never() ).start();
    verify( mockSchedulerResource, never() ).start();
  }

  @Test
  public void testDoImportAuthorizedImportOfAPausedSchedulerUsesTheAuthorizedRestart() throws Exception {
    // The scheduler was already paused before the import, so this import does not own the pause and keeps the
    // authorization-checked restart.
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.PAUSED );

    doImport( false, false, request );

    verify( mockScheduler ).pause();
    verify( mockScheduler, never() ).start();
    verify( mockSchedulerResource ).start();
  }

  @Test
  public void testDoImportCheckedPauseFailureIsWrappedAndStillRestarts() throws Exception {
    SchedulerException pauseFailure = new SchedulerException( "quartz cannot enter standby" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    doThrow( pauseFailure ).when( mockScheduler ).pause();

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The pause failure was expected" );
    } catch ( IllegalStateException thrown ) {
      Assert.assertSame( pauseFailure, thrown.getCause() );
    }

    verify( mockScheduler ).start();
    verify( mockSchedulerResource, never() ).createJob( ArgumentMatchers.any( IJobScheduleRequest.class ) );
  }

  @Test
  public void testDoImportRunningSchedulerIsRestartedDirectlyAndVerified() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );

    doImport( true, false, request );

    verify( mockScheduler ).pause();
    verify( mockScheduler ).start();
    verify( mockScheduler, times( 2 ) ).getStatus();
    verify( mockSchedulerResource, never() ).start();
    verify( mockLogger ).debug( "Successfully started the scheduler" );
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportRestartThatLeavesTheSchedulerPausedIsReported() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() )
      .thenReturn( IScheduler.SchedulerStatus.RUNNING, IScheduler.SchedulerStatus.PAUSED );

    try {
      doImport( true, false, request );
      Assert.fail( "A scheduler left paused was expected to fail the import" );
    } catch ( IllegalStateException thrown ) {
      Assert.assertEquals( "The scheduler is PAUSED after being restarted", thrown.getMessage() );
      verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, thrown );
    }

    verify( mockScheduler ).start();
    verify( mockLogger, never() ).debug( "Successfully started the scheduler" );
  }

  @Test
  public void testDoImportDirectRestartFailureIsAttachedToTheImportFailure() throws Exception {
    RuntimeException importFailure = new RuntimeException( "session expired" );
    SchedulerException startFailure = new SchedulerException( "quartz cannot start" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( importFailure );
    when( mockScheduler.getStatus() ).thenReturn( IScheduler.SchedulerStatus.RUNNING );
    doThrow( startFailure ).when( mockScheduler ).start();

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The import failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( importFailure, thrown );
      Assert.assertEquals( 1, thrown.getSuppressed().length );
      Assert.assertTrue( thrown.getSuppressed()[ 0 ] instanceof IllegalStateException );
      Assert.assertSame( startFailure, thrown.getSuppressed()[ 0 ].getCause() );
    }

    verify( mockSchedulerResource, never() ).start();
  }

  @Test
  public void testDoImportUnknownSchedulerStatusFallsBackToTheAuthorizedRestart() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-123" );
    when( mockScheduler.getStatus() ).thenThrow( new SchedulerException( "status unavailable" ) );

    doImport( false, false, request );

    verify( mockSchedulerResource ).start();
    verify( mockScheduler, never() ).start();
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportSharedImportAndRestartFailureIsNotSelfSuppressed() throws Exception {
    RuntimeException sharedFailure = new RuntimeException( "session expired" );
    when( mockSchedulerResource.getJobsList() ).thenThrow( sharedFailure );
    doThrow( sharedFailure ).when( mockSchedulerResource ).start();

    try {
      doImport( true, false, newScheduleRequest() );
      Assert.fail( "The shared failure was expected" );
    } catch ( RuntimeException thrown ) {
      Assert.assertSame( sharedFailure, thrown );
      Assert.assertEquals( 0, thrown.getSuppressed().length );
    }

    verify( mockLogger ).error( EXPECTED_RESTART_FAILED_MESSAGE, sharedFailure );
  }

  @Test
  public void testDoImportNullJobsListCreatesJob() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    setLineageId( request );
    when( mockSchedulerResource.getJobsList() ).thenReturn( null );
    stubSuccessfulCreation( request, "job-id-123" );

    doImport( false, true, request );

    verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
    verify( mockSchedulerResource ).createJob( request );
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportRequestWithoutLineageIdNeverMatchesExistingJobs() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    IJob existingJob = newExistingJob( "existing-job-id", LINEAGE_ID );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );
    stubSuccessfulCreation( request, "job-id-123" );

    doImport( false, true, request );

    verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
    verify( mockSchedulerResource ).createJob( request );
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportDifferentLineageIdIsNeitherRemovedNorSkipped() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    setLineageId( request );
    IJob existingJob = newExistingJob( "existing-job-id", "lineage-other" );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );
    stubSuccessfulCreation( request, "job-id-123" );

    doImport( false, false, request );

    verify( mockSchedulerResource, never() ).removeJob( ArgumentMatchers.any( IJobRequest.class ) );
    verify( mockSchedulerResource ).createJob( request );
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportOverwriteDuringRestoreRemovesOnlyTheFirstMatchingJobAndLogsIt() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    setLineageId( request );
    IJob firstMatch = newExistingJob( "first-job-id", LINEAGE_ID );
    IJob secondMatch = newExistingJob( "second-job-id", LINEAGE_ID );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Arrays.asList( firstMatch, secondMatch ) );
    stubSuccessfulCreation( request, "job-id-123" );

    doImport( true, true, request );

    verify( mockJobRequest ).setJobId( "first-job-id" );
    verify( mockJobRequest, never() ).setJobId( "second-job-id" );
    verify( mockSchedulerResource ).removeJob( mockJobRequest );
    verify( mockLogger ).debug( ArgumentMatchers.contains( "already exists and overwrite flag is set to true" ) );
    verify( mockSchedulerResource ).createJob( request );
    assertImportedIds( "job-id-123" );
  }

  @Test
  public void testDoImportResponseNotOkWithoutEntityLogsErrorWithEmptyReason() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    Response response = newResponse( Response.Status.INTERNAL_SERVER_ERROR, null );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( response );

    doImport( false, false, request );

    verify( mockLogger ).error( Messages.getInstance()
      .getString( "SolutionImportHandler.ERROR_IMPORTING_SCHEDULE", "TestJob", "" ) );
    assertImportedIds();
  }

  @Test
  public void testDoImportSpaceOnlyInOutputFileRetriesWithUnderscores() throws Exception {
    FakeJobScheduleRequest request =
      newScheduleRequest( "/home/admin/scheduledTransform.ktr", "/home/admin/scheduled Transform*" );
    Response response = newResponse( Response.Status.OK, "job-id-retry" );
    when( mockSchedulerResource.createJob( request ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) ).thenReturn( response );

    doImport( false, false, request );

    Assert.assertEquals( "/home/admin/scheduledTransform.ktr", request.getInputFile() );
    Assert.assertEquals( "/home/admin/scheduled_Transform*", request.getOutputFile() );
    verify( mockSchedulerResource, times( 2 ) ).createJob( request );
    assertImportedIds( "job-id-retry" );
  }

  @Test
  public void testDoImportRetryNotOkIsNeitherRecordedNorLogged() throws Exception {
    FakeJobScheduleRequest request =
      newScheduleRequest( "/home/admin/scheduled Transform.ktr", "/home/admin/scheduled Transform*" );
    Response response = newResponse( Response.Status.INTERNAL_SERVER_ERROR, "retry failed" );
    when( mockSchedulerResource.createJob( request ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) ).thenReturn( response );

    doImport( false, false, request );

    verify( mockSchedulerResource, times( 2 ) ).createJob( request );
    verify( mockLogger, never() ).error( ArgumentMatchers.anyString() );
    verify( mockLogger, never() ).error( ArgumentMatchers.anyString(), ArgumentMatchers.any( Throwable.class ) );
    assertImportedIds();
  }

  @Test
  public void testDoImportRetryOkWithoutEntityIsNotRecorded() throws Exception {
    FakeJobScheduleRequest request =
      newScheduleRequest( "/home/admin/scheduled Transform.ktr", "/home/admin/scheduled Transform*" );
    Response response = newResponse( Response.Status.OK, null );
    when( mockSchedulerResource.createJob( request ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) ).thenReturn( response );

    doImport( false, false, request );

    verify( mockSchedulerResource, times( 2 ) ).createJob( request );
    assertImportedIds();
  }

  @Test
  public void testDoImportRetryFailsLogsTheRetryCauseAndContinues() throws Exception {
    FakeJobScheduleRequest failing =
      newScheduleRequest( "/home/admin/scheduled Transform.ktr", "/home/admin/scheduled Transform*" );
    FakeJobScheduleRequest next = newScheduleRequest( "/home/admin/next.prpt", "/home/admin/next.*" );
    next.setJobName( "NextJob" );
    RuntimeException retryFailure = new RuntimeException( "retry failed" );
    when( mockSchedulerResource.createJob( failing ) )
      .thenThrow( new RuntimeException( "error creating schedule" ) ).thenThrow( retryFailure );
    stubSuccessfulCreation( next, "next-job-id" );

    doImport( true, false, Arrays.asList( failing, next ) );

    verify( mockLogger ).error( Messages.getInstance().getString(
      "SolutionImportHandler.ERROR_0001_ERROR_CREATING_SCHEDULE", "[ TestJob ] cause [ retry failed ]" ),
      retryFailure );
    verify( mockSchedulerResource, times( 2 ) ).createJob( failing );
    verify( mockSchedulerResource ).createJob( next );
    assertImportedIds( "next-job-id" );
    verify( mockLogger ).info( Messages.getInstance()
      .getString( "SolutionImportHandler.INFO_SUCCESSFUL_SCHEDULE_IMPORT_COUNT", 1, 2 ) );
    verify( mockSchedulerResource ).start();
  }

  @Test
  public void testDoImportPerformingRestoreLogsMessages() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    stubSuccessfulCreation( request, "job-id-456" );

    doImport( true, false, request );

    verify( mockLogger ).debug( ArgumentMatchers.contains( "Restoring schedule name [ TestJob" ) );
    verify( mockLogger ).debug( ArgumentMatchers.contains( "Successfully restored schedule [ TestJob" ) );
    verify( mockLogger ).info( Messages.getInstance()
      .getString( "SolutionImportHandler.INFO_SUCCESSFUL_SCHEDULE_IMPORT_COUNT", 1, 1 ) );
    verify( mockLogger ).debug( "Successfully started the scheduler" );
    assertImportedIds( "job-id-456" );
  }

  @Test
  public void testDoImportNullSimpleJobTriggerImportsSuccessfully() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    setLineageId( request );
    stubSuccessfulCreation( request, "null-trigger-job-id" );

    doImport( true, true, request );

    Assert.assertNull( request.getSimpleJobTrigger() );
    verify( mockSchedulerResource ).createJob( request );
    verify( mockSchedulerResource ).start();
    assertImportedIds( "null-trigger-job-id" );
  }

  @Test
  public void testDoImportTriggersPassThroughUntouched() throws Exception {
    // This branch delegates trigger validation to the scheduler; importing must not inspect or convert triggers.
    FakeJobScheduleRequest request = newScheduleRequest();
    ISimpleJobTrigger simpleTrigger = mock( ISimpleJobTrigger.class );
    ICronJobTrigger cronTrigger = mock( ICronJobTrigger.class );
    request.setSimpleJobTrigger( simpleTrigger );
    request.setCronJobTrigger( cronTrigger );
    request.setTimeZone( "America/New_York" );
    setLineageId( request );
    List<IJobScheduleParam> parameters = request.getJobParameters();
    IJob existingJob = newExistingJob( "existing-job-id", LINEAGE_ID );
    when( mockSchedulerResource.getJobsList() ).thenReturn( Collections.singletonList( existingJob ) );
    Response response = newResponse( Response.Status.OK, "unchanged-trigger-job-id" );
    when( mockSchedulerResource.createJob( request ) ).thenAnswer( invocation -> {
      IJobScheduleRequest actual = invocation.getArgument( 0 );
      Assert.assertSame( simpleTrigger, actual.getSimpleJobTrigger() );
      Assert.assertSame( cronTrigger, actual.getCronJobTrigger() );
      Assert.assertSame( parameters, actual.getJobParameters() );
      Assert.assertEquals( "America/New_York", actual.getTimeZone() );
      return response;
    } );

    doImport( true, true, request );

    InOrder order = Mockito.inOrder( mockSchedulerResource );
    order.verify( mockSchedulerResource ).removeJob( mockJobRequest );
    order.verify( mockSchedulerResource ).createJob( request );
    Assert.assertSame( simpleTrigger, request.getSimpleJobTrigger() );
    Assert.assertSame( cronTrigger, request.getCronJobTrigger() );
    Mockito.verifyNoInteractions( simpleTrigger, cronTrigger );
    verify( mockLogger, never() ).warn( ArgumentMatchers.anyString() );
    assertImportedIds( "unchanged-trigger-job-id" );
  }

  @Test
  public void testCreateSchedulerJobNormalStateDoesNotPauseJob() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    Response response = newResponse( Response.Status.OK, "job-id-123" );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( response );

    Assert.assertSame( response, scheduleImportUtil.createSchedulerJob( mockSchedulerResource, request ) );

    verify( mockSchedulerResource ).createJob( request );
    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
  }

  @Test
  public void testCreateSchedulerJobPausedStatePausesJob() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    request.setJobState( JobState.PAUSED );
    Response response = newResponse( Response.Status.OK, "paused-job-id" );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( response );

    try ( MockedStatic<PentahoSystem> pentahoSystemMock = Mockito.mockStatic( PentahoSystem.class ) ) {
      stubPentahoSystem( pentahoSystemMock );
      Assert.assertSame( response, scheduleImportUtil.createSchedulerJob( mockSchedulerResource, request ) );
    }

    verify( mockJobRequest ).setJobId( "paused-job-id" );
    verify( mockSchedulerResource ).pauseJob( mockJobRequest );
  }

  @Test
  public void testCreateSchedulerJobPausedStateFailedCreationDoesNotPauseTheErrorMessage() throws Exception {
    // SchedulerResource.createJob() reports a failure as HTTP 500 with the error message as its entity.
    FakeJobScheduleRequest request = newScheduleRequest();
    request.setJobState( JobState.PAUSED );
    Response errorResponse = newResponse( Response.Status.INTERNAL_SERVER_ERROR, "input file not found" );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( errorResponse );

    Assert.assertSame( errorResponse, scheduleImportUtil.createSchedulerJob( mockSchedulerResource, request ) );
    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
  }

  @Test
  public void testDoImportFailedCreationOfAPausedScheduleReportsTheServerError() throws Exception {
    // The creation error must reach the import log instead of being replaced by a failure to pause a job whose id is
    // that error message.
    FakeJobScheduleRequest request = newScheduleRequest();
    request.setJobState( JobState.PAUSED );
    Response errorResponse = newResponse( Response.Status.INTERNAL_SERVER_ERROR, "input file not found" );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( errorResponse );
    doThrow( new RuntimeException( "no job with that id" ) ).when( mockSchedulerResource )
      .pauseJob( ArgumentMatchers.any( IJobRequest.class ) );

    doImport( false, false, request );

    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
    verify( mockLogger ).error( Messages.getInstance()
      .getString( "SolutionImportHandler.ERROR_IMPORTING_SCHEDULE", "TestJob", "input file not found" ) );
    assertImportedIds();
  }

  @Test
  public void testCreateSchedulerJobPausedStateNullSchedulerReturnsNullWithoutPausing() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    request.setJobState( JobState.PAUSED );

    Assert.assertNull( scheduleImportUtil.createSchedulerJob( null, request ) );

    Mockito.verifyNoInteractions( mockScheduler, mockSchedulerResource );
  }

  @Test
  public void testCreateSchedulerJobPausedStateResponseWithoutEntityDoesNotPause() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    request.setJobState( JobState.PAUSED );
    Response response = newResponse( Response.Status.OK, null );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( response );

    Assert.assertSame( response, scheduleImportUtil.createSchedulerJob( mockSchedulerResource, request ) );

    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
    Mockito.verifyNoInteractions( mockScheduler );
  }

  @Test
  public void testCreateSchedulerJobPausedStateNullResponseDoesNotPause() throws Exception {
    FakeJobScheduleRequest request = newScheduleRequest();
    request.setJobState( JobState.PAUSED );
    when( mockSchedulerResource.createJob( request ) ).thenReturn( null );

    Assert.assertNull( scheduleImportUtil.createSchedulerJob( mockSchedulerResource, request ) );

    verify( mockSchedulerResource, never() ).pauseJob( ArgumentMatchers.any( IJobRequest.class ) );
    Mockito.verifyNoInteractions( mockScheduler );
  }

  @Test
  public void testDoImportNoSchedulerRegisteredFailsBeforePausingAnything() throws Exception {
    when( manifest.getScheduleList() ).thenReturn( Collections.singletonList( newScheduleRequest() ) );

    try ( MockedStatic<PentahoSystem> ignored = Mockito.mockStatic( PentahoSystem.class ) ) {
      try {
        scheduleImportUtil.doImport( importHandler );
        Assert.fail( "A missing scheduler was expected to fail the import" );
      } catch ( NullPointerException thrown ) {
        Assert.assertEquals( "No IScheduler2 scheduler is registered", thrown.getMessage() );
      }
    }

    Mockito.verifyNoInteractions( mockScheduler, mockSchedulerResource );
    assertImportedIds();
  }

  @Test
  public void testCreateSchedulerJobNullSchedulerReturnsNull() throws Exception {
    Assert.assertNull( scheduleImportUtil.createSchedulerJob( null, newScheduleRequest() ) );

    Mockito.verifyNoInteractions( mockScheduler, mockSchedulerResource );
  }

  /**
   * Mutable request implementing only the old branch's scheduler API.
   */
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
    public void setPdiParameters( Map<String, String> parameters ) {
      this.pdiParameters = parameters;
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
