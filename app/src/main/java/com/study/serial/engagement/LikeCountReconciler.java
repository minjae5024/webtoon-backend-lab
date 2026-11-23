package com.study.serial.engagement;

import java.time.LocalDate;

import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.stereotype.Component;

/** 하루 한 번 좋아요 수를 대조 보정한다. 실행 날짜가 작업 식별 매개변수다. */
@Component
public class LikeCountReconciler {

	private final JobOperator jobOperator;

	private final Job job;

	LikeCountReconciler(JobOperator jobOperator, @Qualifier("likeCountReconcileJob") Job job) {
		this.jobOperator = jobOperator;
		this.job = job;
	}

	/** 고친 회차 수를 돌려준다. */
	public long reconcile(LocalDate runDate) throws Exception {
		JobExecution execution = this.jobOperator.start(this.job,
				new JobParametersBuilder().addString("runDate", runDate.toString()).toJobParameters());
		return execution.getStepExecutions().stream().mapToLong(StepExecution::getWriteCount).sum();
	}

}
