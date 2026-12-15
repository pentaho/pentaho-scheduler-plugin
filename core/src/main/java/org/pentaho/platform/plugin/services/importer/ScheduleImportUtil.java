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

import org.apache.commons.collections.CollectionUtils;

import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.importexport.IImportHelper;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IJobRequest;
import org.pentaho.platform.api.scheduler2.IJobScheduleParam;
import org.pentaho.platform.api.scheduler2.IJobScheduleRequest;
import org.pentaho.platform.api.scheduler2.IJobTrigger;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.api.scheduler2.ISchedulerResource;
import org.pentaho.platform.api.scheduler2.JobState;
import org.pentaho.platform.api.scheduler2.SchedulerException;
import org.pentaho.platform.api.scheduler2.SimpleJobTrigger;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.plugin.services.importexport.ImportSession;
import org.pentaho.platform.plugin.services.messages.Messages;
import org.pentaho.platform.security.policy.rolebased.actions.SchedulerAction;

import jakarta.ws.rs.core.Response;
import org.pentaho.platform.scheduler2.quartz.QuartzScheduler;

import java.io.File;
import java.io.Serializable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Imports schedule definitions from the active platform import session.
 * <p>
 * The scheduler is paused while schedules are inspected, replaced, and created. Once paused, a restart is attempted
 * regardless of whether the import completes successfully. A restart failure is propagated unless another import
 * failure is already in flight, in which case it is attached to the original failure as a suppressed exception.
 * <p>
 * Only {@link Exception}s are handled. {@link Error}s are deliberately not caught: they can't be handled safely here
 * (even logging may fail under an {@link OutOfMemoryError}), so they propagate unchanged.
 */
public class ScheduleImportUtil implements IImportHelper {
  private static final String RESERVEDMAPKEY_LINEAGE_ID = "lineage-id";
  private static final String SCHEDULE_IMPORT_UTIL_NAME ="schedule-import-util";

  public ScheduleImportUtil() {
    super();
  }

  public void registerAsHelper() {
    PentahoSystem.get( SolutionImportHandler.class, "solutionImportHandler", null ).addImportHelper( this );
  }

  /**
   * Imports all schedules from the active import manifest.
   * <p>
   * Individual schedule-creation failures are logged with their causes and do not stop the remaining schedules.
   * Failures outside that per-schedule creation boundary are propagated after an attempt to restart the scheduler; a
   * restart failure is then attached to them as a suppressed exception rather than replacing them.
   *
   * @param solutionImportHandler the import context supplying overwrite behavior and logging
   */
  @Override
  public void doImport( IImportHelper.ImportContext solutionImportHandler ) {
    List<IJobScheduleRequest> scheduleList = getScheduleList();
    if ( solutionImportHandler.isPerformingRestore() ) {
      solutionImportHandler.getLogger().info( Messages.getInstance().getString( "SolutionImportHandler.INFO_START_IMPORT_SCHEDULE" ) );
    }
    if ( CollectionUtils.isNotEmpty( scheduleList ) ) {
      importWhileSchedulerPaused( solutionImportHandler, scheduleList );
    }
    if ( solutionImportHandler.isPerformingRestore() ) {
      solutionImportHandler.getLogger().info( Messages.getInstance().getString( "SolutionImportHandler.INFO_END_IMPORT_SCHEDULE" ) );
    }
  }

  /**
   * Pauses the scheduler, imports the schedules and restarts the scheduler whether or not the import succeeded.
   * <p>
   * No {@code finally} block is used: the restart runs in the failure path, where a restart failure is attached to the
   * in-flight import failure, and again in the success path, where it propagates.
   *
   * @param solutionImportHandler the import context supplying overwrite behavior and logging
   * @param scheduleList the schedules to import, never empty
   */
  private void importWhileSchedulerPaused( IImportHelper.ImportContext solutionImportHandler,
                                           List<IJobScheduleRequest> scheduleList ) {
    if ( solutionImportHandler.isPerformingRestore() ) {
      solutionImportHandler.getLogger().info( Messages.getInstance().getString( "SolutionImportHandler.INFO_COUNT_SCHEDULUE", scheduleList.size() ) );
    }
    IScheduler scheduler = getScheduler();
    ISchedulerResource schedulerResource = scheduler.createSchedulerResource();
    // One authorization decision governs both the pause and the restart: a caller that may not schedule neither pauses
    // nor restarts the scheduler, and one that may pauses it here directly, so this import owns that pause.
    boolean scheduleAllowed = isScheduleAllowed();
    boolean pausedByThisImport = scheduleAllowed && isRunning( scheduler );
    if ( scheduleAllowed && solutionImportHandler.isPerformingRestore() ) {
      solutionImportHandler.getLogger().debug( "Pausing the scheduler before the start of the restore process" );
    }
    try {
      // The pause itself is guarded too: it can fail after the scheduler is already paused (for example while
      // persisting its state), and everything after it, logging included, must also lead to a restart.
      if ( scheduleAllowed ) {
        pauseScheduler( scheduler );
        if ( solutionImportHandler.isPerformingRestore() ) {
          solutionImportHandler.getLogger().debug( "Successfully paused the scheduler" );
        }
      }
      importSchedules( scheduler, schedulerResource, solutionImportHandler, scheduleList );
    } catch ( Exception importFailure ) {
      // The restart failure, if any, is attached to this failure instead of masking it.
      if ( scheduleAllowed ) {
        restartSchedulerAfterImportFailure( scheduler, schedulerResource, pausedByThisImport, solutionImportHandler,
          importFailure );
      }
      throw importFailure;
    }
    if ( scheduleAllowed ) {
      restartScheduler( scheduler, schedulerResource, pausedByThisImport, solutionImportHandler );
    }
  }

  private void importSchedules( IScheduler scheduler, ISchedulerResource schedulerResource,
                                IImportHelper.ImportContext solutionImportHandler,
                                List<IJobScheduleRequest> scheduleList ) {
    int successfulScheduleImportCount = 0;
    for ( IJobScheduleRequest jobScheduleRequest : scheduleList ) {
      if ( importSchedule( scheduler, schedulerResource, solutionImportHandler, jobScheduleRequest ) ) {
        successfulScheduleImportCount++;
      }
    }
    if ( solutionImportHandler.isPerformingRestore() ) {
      solutionImportHandler.getLogger().info( Messages.getInstance()
        .getString( "SolutionImportHandler.INFO_SUCCESSFUL_SCHEDULE_IMPORT_COUNT", successfulScheduleImportCount, scheduleList.size() ) );
    }
  }

  /**
   * Imports a single schedule.
   *
   * @return {@code true} when the schedule was created and recorded in the import session
   */
  private boolean importSchedule( IScheduler scheduler, ISchedulerResource schedulerResource,
                                  IImportHelper.ImportContext solutionImportHandler,
                                  IJobScheduleRequest jobScheduleRequest ) {
    if ( solutionImportHandler.isPerformingRestore() ) {
      solutionImportHandler.getLogger().debug( "Restoring schedule name [ " + jobScheduleRequest.getJobName() + "] inputFile [ " + jobScheduleRequest.getInputFile() + " ] outputFile [ " + jobScheduleRequest.getOutputFile() + "]" );
    }
    boolean jobExists = isExistingJobKept( scheduler, schedulerResource, solutionImportHandler, jobScheduleRequest );

    if ( !convertFromPreTimeZoneTrigger( jobScheduleRequest, solutionImportHandler ) ) {
      return false;
    }
    if ( jobExists ) {
      solutionImportHandler.getLogger().info( Messages.getInstance()
        .getString( "DefaultImportHandler.ERROR_0009_OVERWRITE_CONTENT", jobScheduleRequest.toString() ) );
      return false;
    }
    return createJob( schedulerResource, solutionImportHandler, jobScheduleRequest );
  }

  /**
   * Looks for an existing job with the same lineage id. When the overwrite flag is set, the first such job is removed
   * so that the schedule can be added again.
   *
   * @return {@code true} when a job with the same lineage id exists and was kept
   */
  private boolean isExistingJobKept( IScheduler scheduler, ISchedulerResource schedulerResource,
                                     IImportHelper.ImportContext solutionImportHandler,
                                     IJobScheduleRequest jobScheduleRequest ) {
    List<IJob> jobs = schedulerResource.getJobsList();
    if ( jobs == null ) {
      return false;
    }
    Serializable lineageId = getLineageId( jobScheduleRequest );
    boolean jobExists = false;
    // We will check the existing job in the repository. If the job being imported exists, we will remove it from the repository
    for ( IJob job : jobs ) {
      if ( lineageId != null && lineageId.equals( job.getJobParams().get( RESERVEDMAPKEY_LINEAGE_ID ) ) ) {
        if ( solutionImportHandler.isOverwriteFile() ) {
          removeExistingJob( scheduler, schedulerResource, solutionImportHandler, jobScheduleRequest, job );
          return false;
        }
        jobExists = true;
      }
    }
    return jobExists;
  }

  private Serializable getLineageId( IJobScheduleRequest jobScheduleRequest ) {
    //paramRequest to map<String, Serializable>
    Map<String, Serializable> mapParamsRequest = new HashMap<>();
    for ( IJobScheduleParam paramRequest : jobScheduleRequest.getJobParameters() ) {
      mapParamsRequest.put( paramRequest.getName(), paramRequest.getValue() );
    }
    return mapParamsRequest.get( RESERVEDMAPKEY_LINEAGE_ID );
  }

  private void removeExistingJob( IScheduler scheduler, ISchedulerResource schedulerResource,
                                  IImportHelper.ImportContext solutionImportHandler,
                                  IJobScheduleRequest jobScheduleRequest, IJob job ) {
    if ( solutionImportHandler.isPerformingRestore() ) {
      solutionImportHandler.getLogger().debug( "Schedule  [ " + jobScheduleRequest.getJobName() + "] already exists and overwrite flag is set to true. Removing the job so we can add it again" );
    }
    IJobRequest jobRequest = scheduler.createJobRequest();
    jobRequest.setJobId( job.getJobId() );
    schedulerResource.removeJob( jobRequest );
  }

  /**
   * Creates the scheduler job, retrying once with underscores instead of spaces in the file names if that fails.
   *
   * @return {@code true} when the schedule was created and recorded in the import session
   */
  private boolean createJob( ISchedulerResource schedulerResource, IImportHelper.ImportContext solutionImportHandler,
                             IJobScheduleRequest jobScheduleRequest ) {
    try {
      Response response = createSchedulerJob( schedulerResource, jobScheduleRequest );
      if ( response.getStatus() == Response.Status.OK.getStatusCode() ) {
        if ( response.getEntity() != null ) {
          // get the schedule job id from the response and add it to the import session
          ImportSession.getSession().addImportedScheduleJobId( response.getEntity().toString() );
          if ( solutionImportHandler.isPerformingRestore() ) {
            solutionImportHandler.getLogger().debug( "Successfully restored schedule [ " + jobScheduleRequest.getJobName() + " ] " );
          }
          return true;
        }
      } else {
        solutionImportHandler.getLogger().error( Messages.getInstance().getString( "SolutionImportHandler.ERROR_IMPORTING_SCHEDULE", jobScheduleRequest.getJobName(), response.getEntity() != null
          ? response.getEntity().toString() : "" ) );
      }
      return false;
    } catch ( Exception e ) {
      return retryJobWithoutSpaces( schedulerResource, solutionImportHandler, jobScheduleRequest, e );
    }
  }

  /**
   * Retries a failed job creation with underscores instead of spaces in the file names.
   * <p>
   * There is a scenario where, if the scheduled file has a space in its name, it won't work: the DI server replaces
   * spaces with underscores, and the export mechanism can't determine whether that needs to happen. So if the import
   * failed and there is a space in the path, try again with the space(s) replaced.
   *
   * @param failure the failure of the first attempt
   * @return {@code true} when the retried schedule was created and recorded in the import session
   */
  private boolean retryJobWithoutSpaces( ISchedulerResource schedulerResource,
                                         IImportHelper.ImportContext solutionImportHandler,
                                         IJobScheduleRequest jobScheduleRequest, Exception failure ) {
    if ( !jobScheduleRequest.getInputFile().contains( " " ) && !jobScheduleRequest.getOutputFile().contains( " " ) ) {
      // log it and keep going. we shouldn't stop processing all schedules just because one fails.
      solutionImportHandler.getLogger().error( Messages.getInstance()
        .getString( "SolutionImportHandler.ERROR_0001_ERROR_CREATING_SCHEDULE",
          "[ " + jobScheduleRequest.getJobName() + " ] cause [ " + failure + " ]" ), failure );
      return false;
    }
    solutionImportHandler.getLogger().debug( Messages.getInstance()
      .getString( "SolutionImportHandler.SchedulesWithSpaces", jobScheduleRequest.getInputFile() ) );
    File inFile = new File( jobScheduleRequest.getInputFile() );
    File outFile = new File( jobScheduleRequest.getOutputFile() );
    String inputFileName = inFile.getParent() + RepositoryFile.SEPARATOR
      + inFile.getName().replace( " ", "_" );
    String outputFileName = outFile.getParent() + RepositoryFile.SEPARATOR
      + outFile.getName().replace( " ", "_" );
    jobScheduleRequest.setInputFile( inputFileName );
    jobScheduleRequest.setOutputFile( outputFileName );
    try {
      if ( !File.separator.equals( RepositoryFile.SEPARATOR ) ) {
        // on windows systems, the backslashes will result in the file not being found in the repository
        jobScheduleRequest.setInputFile( inputFileName.replace( File.separator, RepositoryFile.SEPARATOR ) );
        jobScheduleRequest
          .setOutputFile( outputFileName.replace( File.separator, RepositoryFile.SEPARATOR ) );
      }
      Response response = createSchedulerJob( schedulerResource, jobScheduleRequest );
      if ( response.getStatus() == Response.Status.OK.getStatusCode() && response.getEntity() != null ) {
        // get the schedule job id from the response and add it to the import session
        ImportSession.getSession().addImportedScheduleJobId( response.getEntity().toString() );
        return true;
      }
    } catch ( Exception ex ) {
      // log it and keep going. we shouldn't stop processing all schedules just because one fails.
      solutionImportHandler.getLogger().error( Messages.getInstance()
        .getString( "SolutionImportHandler.ERROR_0001_ERROR_CREATING_SCHEDULE", "[ " + jobScheduleRequest.getJobName() + " ] cause [ " + ex.getMessage() + " ]" ), ex );
    }
    return false;
  }

  private static boolean isRunning( IScheduler scheduler ) {
    try {
      return scheduler.getStatus() == IScheduler.SchedulerStatus.RUNNING;
    } catch ( SchedulerException e ) {
      return false;
    }
  }

  /**
   * Indicates whether the caller may manage the scheduler, using the same check as {@code SchedulerService}. When the
   * policy is missing or cannot be evaluated the caller is treated as not authorized. It is evaluated once per import,
   * so that the pause and the restart can never be governed by different authorization decisions.
   */
  private static boolean isScheduleAllowed() {
    try {
      IAuthorizationPolicy policy = PentahoSystem.get( IAuthorizationPolicy.class );
      return policy != null && policy.isAllowed( SchedulerAction.NAME );
    } catch ( Exception e ) {
      return false;
    }
  }

  /**
   * Pauses the scheduler on behalf of an import that was authorized to do so. {@code SchedulerResource.pause()} is not
   * used because it repeats the authorization check, which could then disagree with the decision this import's restart
   * relies on.
   */
  private static void pauseScheduler( IScheduler scheduler ) {
    try {
      scheduler.pause();
    } catch ( SchedulerException e ) {
      throw new IllegalStateException( e );
    }
  }

  /**
   * Restarts the scheduler that the import paused.
   * <p>
   * When this import paused a running scheduler, it is restarted through {@link IScheduler} directly and the resulting
   * state is verified. {@code SchedulerResource.start()} silently skips the restart when the caller is no longer
   * authorized to schedule, for example once the HTTP session of a long restore expires, which would leave the
   * server-wide scheduler paused. When the scheduler wasn't running before the import, the authorized
   * {@code SchedulerResource.start()} is used instead. This is only called for imports that were allowed to pause it.
   *
   * @param pausedByThisImport whether this import paused a running scheduler
   * @throws IllegalStateException if the scheduler could not be restarted or is not running afterwards
   */
  private static void startScheduler( IScheduler scheduler, ISchedulerResource schedulerResource,
                                      boolean pausedByThisImport ) {
    if ( !pausedByThisImport ) {
      schedulerResource.start();
      return;
    }
    try {
      scheduler.start();
      IScheduler.SchedulerStatus status = scheduler.getStatus();
      if ( status != IScheduler.SchedulerStatus.RUNNING ) {
        throw new IllegalStateException( "The scheduler is " + status + " after being restarted" );
      }
    } catch ( SchedulerException e ) {
      throw new IllegalStateException( e );
    }
  }

  /**
   * Restarts the scheduler after a successful import. A restart failure is logged and propagated.
   */
  private void restartScheduler( IScheduler scheduler, ISchedulerResource schedulerResource, boolean pausedByThisImport,
                                 IImportHelper.ImportContext solutionImportHandler ) {
    try {
      // Only the restart itself is guarded. Reporting it must not be able to masquerade as a restart failure.
      startScheduler( scheduler, schedulerResource, pausedByThisImport );
    } catch ( Exception restartFailure ) {
      logRestartFailure( solutionImportHandler, restartFailure );
      throw restartFailure;
    }
    logSchedulerRestarted( solutionImportHandler );
  }

  /**
   * Restarts the scheduler while an import failure is propagating, without throwing an exception.
   * <p>
   * A restart failure must not replace the in-flight import failure, so it is attached to it as a suppressed
   * exception. The suppression is recorded before logging, because the import logger can itself fail in exactly these
   * sequences.
   */
  private void restartSchedulerAfterImportFailure( IScheduler scheduler, ISchedulerResource schedulerResource,
                                                   boolean pausedByThisImport,
                                                   IImportHelper.ImportContext solutionImportHandler,
                                                   Exception importFailure ) {
    try {
      startScheduler( scheduler, schedulerResource, pausedByThisImport );
    } catch ( Exception restartFailure ) {
      // A shared instance cannot suppress itself: addSuppressed would throw and replace the import failure.
      if ( restartFailure != importFailure ) {
        importFailure.addSuppressed( restartFailure );
      }
      logRestartFailure( solutionImportHandler, restartFailure );
      return;
    }
    logSchedulerRestarted( solutionImportHandler );
  }

  /**
   * Logs a scheduler restart failure without throwing an exception.
   * <p>
   * This can be called while another failure is already propagating. The import logger
   * writes to the restore log, which can itself be unusable in precisely those failure sequences, so a logging failure
   * is attached to the restart failure rather than allowed to escape and mask the original one.
   *
   * @param solutionImportHandler the import context supplying the logger
   * @param restartFailure the scheduler restart failure to report
   */
  private void logRestartFailure( IImportHelper.ImportContext solutionImportHandler, Exception restartFailure ) {
    try {
      solutionImportHandler.getLogger().error(
        Messages.getInstance().getString( "SolutionImportHandler.ERROR_0002_SCHEDULER_RESTART_FAILED" ),
        restartFailure );
    } catch ( Exception loggingFailure ) {
      if ( loggingFailure != restartFailure ) {
        restartFailure.addSuppressed( loggingFailure );
      }
    }
  }

  /**
   * Reports a successful scheduler restart without throwing an exception.
   * <p>
   * This runs after the restart guard, possibly while another failure is still propagating. A
   * failure of the import logger must therefore neither mask that failure nor turn a completed restore into a failed
   * one, so it is deliberately swallowed: the logger is the very thing that failed, leaving nowhere to report it.
   *
   * @param solutionImportHandler the import context supplying the logger
   */
  private void logSchedulerRestarted( IImportHelper.ImportContext solutionImportHandler ) {
    if ( !solutionImportHandler.isPerformingRestore() ) {
      return;
    }
    try {
      solutionImportHandler.getLogger().debug( "Successfully started the scheduler" );
    } catch ( Exception loggingFailure ) {
      // Intentionally ignored - see the method javadoc.
    }
  }

  public Response createSchedulerJob( ISchedulerResource scheduler, IJobScheduleRequest jobScheduleRequest ) {
    if ( scheduler == null ) {
      return null;
    }
    Response rs = (Response) scheduler.createJob( jobScheduleRequest );
    // Only a job that was actually created, and so has an id, can be paused. A failed creation also carries an entity,
    // its error message, which must not be mistaken for a job id.
    if ( jobScheduleRequest.getJobState() != JobState.NORMAL && rs != null
      && rs.getStatus() == Response.Status.OK.getStatusCode() && rs.getEntity() != null ) {
      IJobRequest jobRequest = getScheduler().createJobRequest();
      jobRequest.setJobId( rs.getEntity().toString() );
      scheduler.pauseJob( jobRequest );
    }
    return rs;
  }

  private static IScheduler getScheduler() {
    return Objects.requireNonNull( PentahoSystem.get( IScheduler.class, "IScheduler2", null ), //$NON-NLS-1$
      "No IScheduler2 scheduler is registered" );
  }

  protected List<IJobScheduleRequest> getScheduleList() {
    return ImportSession.getSession().getManifest().getScheduleList();
  }

  protected boolean convertFromPreTimeZoneTrigger( IJobScheduleRequest jobScheduleRequest,
                                                               IImportHelper.ImportContext solutionImportHandler ) {
    IJobTrigger jobTrigger = jobScheduleRequest.getSimpleJobTrigger();
    if ( !( jobTrigger instanceof SimpleJobTrigger simpleJobTrigger ) ) {
      // don't skip, nothing to do here
      return true;
    }
    if ( triggerIsPreTimeZoneSupport( simpleJobTrigger ) ) {
      // RUN_ONCE triggers are valid with any interval (including 0) and need no conversion
      if ( QuartzScheduler.UI_PASS_PARAM_RUN_ONCE.equalsIgnoreCase( simpleJobTrigger.getUiPassParam() ) ) {
        return true;
      }
      // See if the scheduler will have a problem with this trigger
      int interval = (int) simpleJobTrigger.getRepeatInterval();
      if ( interval <= 0 ) {
        // this would have been a problem even pre-timezone support, report an error
        solutionImportHandler.getLogger().error( Messages.getInstance()
          .getString( "SolutionImportHandler.ERROR_IMPORTING_SCHEDULE", "[ " + jobScheduleRequest.getJobName() + " ]"
            , "Repeat interval <= 0 in import file" ) );
        return false;
      }
      if ( simpleJobTrigger.getUiPassParam() == null ) {
        // Assume SECONDS and log a warning. The trigger needs no further modification since the interval specified
        // will be valid.
        simpleJobTrigger.setUiPassParam( QuartzScheduler.UI_PASS_PARAM_SECONDS );
        solutionImportHandler.getLogger().warn( Messages.getInstance()
          .getString( "SolutionImportHandler.WARN_UI_PASS_PARAM", "[ " + jobScheduleRequest.getJobName() + " ]" ));
      }
      int calculatedInterval;
      try {
        calculatedInterval = QuartzScheduler.calculateTriggerInterval( simpleJobTrigger, interval );
      } catch ( IllegalArgumentException e ) {
        // if we get here, the UiPassParam was a weird value and we should not try to import this trigger.
        solutionImportHandler.getLogger().error( Messages.getInstance()
          .getString( "SolutionImportHandler.ERROR_INVALID_JOB_TRIGGER", "[ " + jobScheduleRequest.getJobName() + " ]"
            , "Unknown UiPassParam: " + simpleJobTrigger.getUiPassParam() ) );
        return false;
      }
      if ( calculatedInterval <= 0 ) {
        // the interval value and the UiPassParam don't align because the number of seconds in the interval is less
        // than the number of seconds in one of that unit; e.g. MINUTES and the interval is less than 60.
        // force this to import as a SECONDS trigger and log a warning
        solutionImportHandler.getLogger().warn( Messages.getInstance()
          .getString( "SolutionImportHandler.WARN_PRE_TIMEZONE_SUPPORT_TRIGGER",
            "[ " + jobScheduleRequest.getJobName() + " ]", interval, simpleJobTrigger.getUiPassParam() ) );
        simpleJobTrigger.setUiPassParam( QuartzScheduler.UI_PASS_PARAM_SECONDS );
      }
    }
    return true;
  }

  protected boolean triggerIsPreTimeZoneSupport( SimpleJobTrigger simpleTrigger ) {
    return simpleTrigger.getStartDay() == -1 && simpleTrigger.getStartMonth() == -1 && simpleTrigger.getStartYear() == -1
      && simpleTrigger.getStartHour() == -1 && simpleTrigger.getStartMin() == -1;
  }

  @Override public String getName() {
    return SCHEDULE_IMPORT_UTIL_NAME;
  }
}
