package eionet.xmlconv.jobExecutor.scriptExecution.services.fme.impl;

import eionet.xmlconv.jobExecutor.Constants;
import eionet.xmlconv.jobExecutor.Properties;
import eionet.xmlconv.jobExecutor.exceptions.*;
import eionet.xmlconv.jobExecutor.jpa.entities.FmeJobsAsync;
import eionet.xmlconv.jobExecutor.jpa.services.FmeJobsAsyncService;
import eionet.xmlconv.jobExecutor.models.Script;
import eionet.xmlconv.jobExecutor.rabbitmq.config.RabbitMQConfig;
import eionet.xmlconv.jobExecutor.rabbitmq.model.WorkerJobInfoRabbitMQResponseMessage;
import eionet.xmlconv.jobExecutor.rabbitmq.service.RabbitMQSender;
import eionet.xmlconv.jobExecutor.scriptExecution.services.DataRetrieverService;
import eionet.xmlconv.jobExecutor.scriptExecution.services.fme.FmeJobStatus;
import eionet.xmlconv.jobExecutor.scriptExecution.services.fme.FmeQueryAsynchronousHandler;
import eionet.xmlconv.jobExecutor.scriptExecution.services.fme.FmeServerCommunicator;
import eionet.xmlconv.jobExecutor.utils.GenericHandlerUtils;
import eionet.xmlconv.jobExecutor.utils.Utils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@Service
public class FmeQueryAsynchronousHandlerImpl implements FmeQueryAsynchronousHandler {

    @Value(("${fme_timeout}"))
    private Integer fmeTimeOutProperty;

    @Autowired(required = false)
    private FmeJobsAsyncService fmeJobsAsyncService;
    private FmeServerCommunicator fmeServerCommunicator;
    private RabbitMQSender rabbitMQSender;
    private DataRetrieverService dataRetrieverService;
    private static final Logger LOGGER = LoggerFactory.getLogger(FmeQueryAsynchronousHandlerImpl.class);

    @Autowired
    public FmeQueryAsynchronousHandlerImpl(FmeServerCommunicator fmeServerCommunicator, RabbitMQSender rabbitMQSender,
                                           DataRetrieverService dataRetrieverService) {
        this.fmeServerCommunicator = fmeServerCommunicator;
        this.rabbitMQSender = rabbitMQSender;
        this.dataRetrieverService = dataRetrieverService;
    }

    @Override
    public synchronized void pollFmeServerForResults(Script script, String folderName) throws DatabaseException, GenericFMEexception, RetryCountForGettingJobResultReachedException, InterruptedException, FmeAuthorizationException, FMEBadRequestException, FmeCommunicationException {
        WorkerJobInfoRabbitMQResponseMessage response = new WorkerJobInfoRabbitMQResponseMessage();
        Optional<FmeJobsAsync> fmeJobsAsync = fmeJobsAsyncService.findById(Integer.parseInt(script.getJobId()));
        if (!fmeJobsAsync.isPresent()) {
            return;
        }
        if (checkResultIfReady(fmeJobsAsync.get(), script, fmeServerCommunicator)) {
            String jobId = script.getJobId();

            try {
                Integer jobExecutionStatus = dataRetrieverService.getJobStatus(jobId);
                if (jobExecutionStatus == Constants.JOB_FATAL_ERROR || jobExecutionStatus == Constants.JOB_READY) {
                    return;
                }
            } catch (ConvertersCommunicationException e) {
                LOGGER.error("Error finding status from converters for job " + jobId);
            }

            fmeServerCommunicator.getResultFiles(jobId, folderName, script.getStrResultFile());
            fmeServerCommunicator.deleteFolder(jobId, folderName);

            response.setJobExecutorName(Properties.RANCHER_POD_NAME);
            response.setErrorExists(false).setScript(script).setJobExecutorStatus(Constants.WORKER_READY).setHeartBeatQueue(RabbitMQConfig.queue)
                    .setJobExecutorType(GenericHandlerUtils.getJobExecutorType(Properties.rancherJobExecutorType)).setScript(script);
            sendResponseToConverters(jobId, response);
            fmeJobsAsyncService.deleteById(Integer.parseInt(jobId));
        }
    }

    protected synchronized boolean checkResultIfReady(FmeJobsAsync jobAsyncEntry, Script script, FmeServerCommunicator fmeServerCommunicator) throws RetryCountForGettingJobResultReachedException, FMEBadRequestException, FmeCommunicationException, GenericFMEexception, FmeAuthorizationException, DatabaseException {
        int count = jobAsyncEntry.getCount();
        String convertersJobId = script.getJobId();
        if (jobAsyncEntry.getTimestamp() != null) {
            // will wait 'fmeTimeOutProperty' before trying to retry the FME call
            Duration duration = Duration.between(jobAsyncEntry.getTimestamp(), Instant.now());
            if (duration.toMillis() < fmeTimeOutProperty) {
                return false;
            }
        }
        while (count < jobAsyncEntry.getRetries()) {
            String logMessage = "Retry " + count + " for polling for status of FME job: " + jobAsyncEntry.getFmeJobId();
            if (!Utils.isNullStr(convertersJobId)) {
                logMessage += " .Converters job id is: " + convertersJobId;
            }
            LOGGER.info(logMessage);
            FmeJobStatus jobStatus = fmeServerCommunicator.getJobStatus(jobAsyncEntry.getFmeJobId().toString(), script);
            switch (jobStatus) {
                case QUEUED:
                case RUNNING: {
                    if (count + 1 == jobAsyncEntry.getRetries()) {
                        String message = "Failed for last Retry number: " + count + ". Received status: " + jobStatus;
                        if (!Utils.isNullStr(convertersJobId)) {
                            message += " .Converters job id is: " + convertersJobId;
                        }
                        throw new RetryCountForGettingJobResultReachedException(message);
                    } else {
                        String message = "Fme Request Process is still in progress for -- Source file: " +
                                script.getOrigFileUrl() + " -- FME workspace: " + script.getScriptSource() + " -- Response: " +
                                jobStatus + " -- #Retry: " + count;
                        if (!Utils.isNullStr(convertersJobId)) {
                            message += " Converters job id is: " + convertersJobId;
                        }
                        LOGGER.error(message);
                        jobAsyncEntry.setTimestamp(Instant.now());
                    }
                    jobAsyncEntry.setCount(++count).setProcessing(false);
                    fmeJobsAsyncService.save(jobAsyncEntry);
                    return false;
                }
                case CANCELLED:
                case FAILURE: {
                    throw new GenericFMEexception("Received result status: " + jobStatus + " ,for job Id #" + script.getFmeJobId());
                }
                case SUCCESS:
                    return true;
                default:
                    throw new IllegalStateException("Unexpected value: " + jobStatus);
            }
        }
        throw new RetryCountForGettingJobResultReachedException("Retry count reached with no result.");
    }

    @Override
    public void sendResponseToConverters(String jobId, WorkerJobInfoRabbitMQResponseMessage response) {
        LOGGER.info("Execution of job {} was completed", jobId);
        // The thread is forced to wait for 'timeoutMilisecs' before sending the message to converters in order for the result of the job to be written properly. Refs #140608
        LOGGER.info("Job with id {} is waiting for {} ms.", jobId, Properties.responseTimeoutMs);
        try {
            Thread.sleep(Properties.responseTimeoutMs);
        } catch (InterruptedException e) {
            LOGGER.error("Job with id {} failed to wait for {} ms.",  jobId, Properties.responseTimeoutMs);
            Thread.currentThread().interrupt();
        }
        rabbitMQSender.sendMessage(response);
    }
}
