----------------------------------------------------------------------
----------------------------------------------------------------------
--	START of Script for i2-watch-scheduler database schema items   --
----------------------------------------------------------------------
----------------------------------------------------------------------

-- Creates the tables used by the i2-watch-scheduler extension.
-- The script can be run repeatedly, and has no GO separators so that it can be appended to an existing script.

IF NOT EXISTS (SELECT 1 FROM sys.schemas WHERE name = 'IS_PS') EXEC('CREATE SCHEMA IS_PS');

-- One row per watch. Times are UTC.
-- owner_user_id is the i2 Analyze user ID that alerts are sent to.
-- owner_principal is sent to the connector as I2-Principal; it matches the user ID only in UserIdentityCompatibilityMode.
-- query_payload is the i2 Connect "payload" object (conditions, seeds) that the gateway would send to the service.
IF OBJECT_ID(N'IS_PS.Watch', N'U') IS NULL
BEGIN
    CREATE TABLE IS_PS.Watch (
        id NVARCHAR(36) NOT NULL CONSTRAINT DF_Watch_Id DEFAULT CONVERT(NVARCHAR(36), NEWID()),
        name NVARCHAR(255) NOT NULL,
        owner_user_id NVARCHAR(255) NOT NULL,
        owner_principal NVARCHAR(255) NOT NULL,
        owner_display_name NVARCHAR(255) NULL,
        connector_id NVARCHAR(255) NOT NULL,
        execution_mode NVARCHAR(16) NOT NULL CONSTRAINT DF_Watch_ExecutionMode DEFAULT 'ALWAYS',
        session_lease_token NVARCHAR(36) NULL,
        session_lease_expires DATETIME2 NULL,
        service_id NVARCHAR(255) NOT NULL,
        query_payload NVARCHAR(MAX) NOT NULL,
        schedule_minutes INT NOT NULL CONSTRAINT DF_Watch_Schedule DEFAULT 60,
        change_type NVARCHAR(20) NOT NULL CONSTRAINT DF_Watch_ChangeType DEFAULT 'NEW_AND_CHANGED',
        stop_rule NVARCHAR(20) NOT NULL CONSTRAINT DF_Watch_StopRule DEFAULT 'CONTINUOUS',
        identity_strategy NVARCHAR(30) NOT NULL CONSTRAINT DF_Watch_Identity DEFAULT 'IMPERSONATION',
        status NVARCHAR(20) NOT NULL CONSTRAINT DF_Watch_Status DEFAULT 'ACTIVE',
        next_run_at DATETIME2 NULL,
        last_run_at DATETIME2 NULL,
        last_success_at DATETIME2 NULL,
        last_error NVARCHAR(2000) NULL,
        created_date DATETIME2 NOT NULL CONSTRAINT DF_Watch_Created DEFAULT SYSUTCDATETIME(),
        modified_date DATETIME2 NOT NULL CONSTRAINT DF_Watch_Modified DEFAULT SYSUTCDATETIME(),
        CONSTRAINT PK_Watch PRIMARY KEY (id),
        CONSTRAINT CK_Watch_Schedule CHECK (schedule_minutes >= 1),
        CONSTRAINT CK_Watch_ChangeType CHECK (change_type IN ('NEW_ONLY', 'NEW_AND_CHANGED')),
        CONSTRAINT CK_Watch_StopRule CHECK (stop_rule IN ('UNTIL_CHANGE', 'CONTINUOUS')),
        CONSTRAINT CK_Watch_Identity CHECK (identity_strategy IN ('IMPERSONATION')),
        CONSTRAINT CK_Watch_ExecutionMode CHECK (execution_mode IN ('ALWAYS', 'SESSION')),
        CONSTRAINT CK_Watch_Status CHECK (status IN ('ACTIVE', 'PAUSED', 'SUSPENDED', 'COMPLETE'))
    );
    CREATE INDEX IX_Watch_Due ON IS_PS.Watch (status, next_run_at);
    CREATE INDEX IX_Watch_Owner ON IS_PS.Watch (owner_user_id);
END;

-- Per-record fingerprints from the last successful run of each watch.
IF OBJECT_ID(N'IS_PS.Watch_Baseline', N'U') IS NULL
BEGIN
    CREATE TABLE IS_PS.Watch_Baseline (
        watch_id NVARCHAR(36) NOT NULL,
        record_id NVARCHAR(400) NOT NULL,
        content_hash CHAR(64) NOT NULL,
        CONSTRAINT PK_Watch_Baseline PRIMARY KEY (watch_id, record_id),
        CONSTRAINT FK_Watch_Baseline_Watch FOREIGN KEY (watch_id) REFERENCES IS_PS.Watch (id) ON DELETE CASCADE
    );
END;

-- Session-mode checks are executed only by the authenticated web client.
IF COL_LENGTH('IS_PS.Watch', 'execution_mode') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD execution_mode NVARCHAR(16) NOT NULL
        CONSTRAINT DF_Watch_ExecutionMode DEFAULT ''ALWAYS''
        CONSTRAINT CK_Watch_ExecutionMode CHECK (execution_mode IN (''ALWAYS'', ''SESSION''))');
IF COL_LENGTH('IS_PS.Watch', 'session_lease_token') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD session_lease_token NVARCHAR(36) NULL');
IF COL_LENGTH('IS_PS.Watch', 'session_lease_expires') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD session_lease_expires DATETIME2 NULL');

-- Version 2 columns, used by the web client plug-in. EXEC is used so the batch compiles before the columns exist.
IF COL_LENGTH('IS_PS.Watch', 'schedule_type') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD schedule_type NVARCHAR(10) NOT NULL CONSTRAINT DF_Watch_ScheduleType DEFAULT ''INTERVAL''
        CONSTRAINT CK_Watch_ScheduleType CHECK (schedule_type IN (''INTERVAL'', ''DAILY''))');
-- Local time of day (HH:mm) in time_zone for DAILY watches.
IF COL_LENGTH('IS_PS.Watch', 'summary_time') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD summary_time CHAR(5) NULL');
-- IANA time zone, for example Europe/London.
IF COL_LENGTH('IS_PS.Watch', 'time_zone') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD time_zone NVARCHAR(64) NULL');
IF COL_LENGTH('IS_PS.Watch', 'count_new') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD count_new BIT NOT NULL CONSTRAINT DF_Watch_CountNew DEFAULT 1');
IF COL_LENGTH('IS_PS.Watch', 'count_changed') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD count_changed BIT NOT NULL CONSTRAINT DF_Watch_CountChanged DEFAULT 1');
IF COL_LENGTH('IS_PS.Watch', 'count_removed') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD count_removed BIT NOT NULL CONSTRAINT DF_Watch_CountRemoved DEFAULT 0');
-- UTC time after which the watch is marked COMPLETE.
IF COL_LENGTH('IS_PS.Watch', 'expires_at') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD expires_at DATETIME2 NULL');
-- Display-only values captured when the watch is created.
IF COL_LENGTH('IS_PS.Watch', 'connector_name') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD connector_name NVARCHAR(255) NULL');
IF COL_LENGTH('IS_PS.Watch', 'service_name') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD service_name NVARCHAR(255) NULL');
IF COL_LENGTH('IS_PS.Watch', 'query_summary') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD query_summary NVARCHAR(2000) NULL');
-- Chart record identifiers of the seeds, as JSON, so results can be re-run in the web client.
IF COL_LENGTH('IS_PS.Watch', 'seed_records') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD seed_records NVARCHAR(MAX) NULL');
-- The same query in the i2 Connect gateway's format (gateway item type IDs), used by the web client to open results.
-- query_payload uses the connector's own IDs, because the scheduled task calls the connector directly.
IF COL_LENGTH('IS_PS.Watch', 'gateway_payload') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch ADD gateway_payload NVARCHAR(MAX) NULL');

-- One row per run of each watch, for the run history shown in the web client.
IF OBJECT_ID(N'IS_PS.Watch_Run', N'U') IS NULL
BEGIN
    CREATE TABLE IS_PS.Watch_Run (
        id BIGINT IDENTITY(1, 1) NOT NULL,
        watch_id NVARCHAR(36) NOT NULL,
        started_at DATETIME2 NOT NULL,
        finished_at DATETIME2 NOT NULL,
        outcome NVARCHAR(30) NOT NULL,
        record_count INT NULL,
        new_count INT NULL,
        changed_count INT NULL,
        removed_count INT NULL,
        error NVARCHAR(2000) NULL,
        alert_seen_at DATETIME2 NULL,
        CONSTRAINT PK_Watch_Run PRIMARY KEY (id),
        CONSTRAINT FK_Watch_Run_Watch FOREIGN KEY (watch_id) REFERENCES IS_PS.Watch (id) ON DELETE CASCADE,
        CONSTRAINT CK_Watch_Run_Outcome CHECK (outcome IN ('BASELINE', 'NO_CHANGES', 'CHANGES_ALERTED',
            'CHANGES_NOT_ALERTED', 'FAILED', 'EXPIRED'))
    );
    CREATE INDEX IX_Watch_Run_Watch ON IS_PS.Watch_Run (watch_id, started_at DESC);
END;

IF COL_LENGTH('IS_PS.Watch_Run', 'alert_seen_at') IS NULL
    EXEC('ALTER TABLE IS_PS.Watch_Run ADD alert_seen_at DATETIME2 NULL');

-- Session-mode changes are delivered by the scheduled task through the authorized alert manager.
IF OBJECT_ID(N'IS_PS.Watch_Alert_Outbox', N'U') IS NULL
BEGIN
    CREATE TABLE IS_PS.Watch_Alert_Outbox (
        id NVARCHAR(36) NOT NULL,
        watch_id NVARCHAR(36) NOT NULL,
        owner_user_id NVARCHAR(255) NOT NULL,
        title NVARCHAR(255) NOT NULL,
        message NVARCHAR(2000) NOT NULL,
        status NVARCHAR(16) NOT NULL CONSTRAINT DF_Watch_Alert_Status DEFAULT 'PENDING',
        attempts INT NOT NULL CONSTRAINT DF_Watch_Alert_Attempts DEFAULT 0,
        next_attempt_at DATETIME2 NOT NULL CONSTRAINT DF_Watch_Alert_Next DEFAULT SYSUTCDATETIME(),
        lease_expires DATETIME2 NULL,
        last_error NVARCHAR(2000) NULL,
        created_at DATETIME2 NOT NULL CONSTRAINT DF_Watch_Alert_Created DEFAULT SYSUTCDATETIME(),
        CONSTRAINT PK_Watch_Alert_Outbox PRIMARY KEY (id),
        CONSTRAINT FK_Watch_Alert_Outbox_Watch FOREIGN KEY (watch_id) REFERENCES IS_PS.Watch (id) ON DELETE CASCADE,
        CONSTRAINT CK_Watch_Alert_Status CHECK (status IN ('PENDING', 'SENDING', 'SENT'))
    );
    CREATE INDEX IX_Watch_Alert_Outbox_Due ON IS_PS.Watch_Alert_Outbox (status, next_attempt_at, lease_expires);
END;

-- The i2 Analyze server connects as a member of i2analyze_role, which has no access to new schemas by default.
IF DATABASE_PRINCIPAL_ID('i2analyze_role') IS NOT NULL
    GRANT SELECT, INSERT, UPDATE, DELETE ON SCHEMA::IS_PS TO i2analyze_role;

----------------------------------------------------------------------
----------------------------------------------------------------------
--	END of Script for i2-watch-scheduler database schema items     --
----------------------------------------------------------------------
----------------------------------------------------------------------
