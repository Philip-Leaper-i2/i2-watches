import { NotebookStatic } from '@i2analyze/notebook-sdk';
import commandSvg from './assets/watch-command.svg';
import alertCommandSvg from './assets/watch-command-alert.svg';
import { collectSessionResultsLocked, tryAcquireSessionChartLock } from './sessionResults';
import { watchApi } from './toolview/api';

declare const notebook: NotebookStatic;

async function main() {
  // 1.8 is the first version with the Collect ribbon tab.
  const api = await notebook.getEntryPointApi('2955b6e2-8e52-4334-abb8-16a1c5ef38b7', '1.8');

  const toolView = api.createToolView({
    name: 'Watched Queries',
    path: './toolview.html',
    size: 'x-large',
  });

  const normalIcon = { type: 'inlineSvg', svg: commandSvg } as const;
  const alertIcon = { type: 'inlineSvg', svg: alertCommandSvg } as const;
  const toggle = api.commands.createCommand({
    id: '34c2e4fc-ce65-443f-a93d-c63a470a0a93',
    name: 'Watched Queries',
    icon: normalIcon,
    type: 'unscoped',
    onExecute: () => {
      if (toolView.isOpen) {
        toolView.close();
      } else {
        toolView.open();
      }
    },
    onSurface: (action, _eventApi, signal) => {
      let checking = false;
      let disposed = false;
      const refreshIcon = async () => {
        if (checking || disposed) {
          return;
        }
        checking = true;
        try {
          const count = await watchApi.unseenAlertCount();
          if (!disposed) {
            action.setIcon(count > 0 ? alertIcon : normalIcon);
          }
        } catch (error) {
          console.error('Watched Queries could not refresh the unread-alert indicator.', error);
        } finally {
          checking = false;
        }
      };
      const updateToggleState = (state: 'open' | 'closed') =>
        action.setToggledState(state === 'open');
      updateToggleState(toolView.isOpen ? 'open' : 'closed');
      const removeStateListener = toolView.addEventListener('state', updateToggleState);
      void refreshIcon();
      const timer = window.setInterval(() => void refreshIcon(), 15_000);
      const cleanup = () => {
        if (disposed) {
          return;
        }
        disposed = true;
        window.clearInterval(timer);
        removeStateListener();
        signal.removeEventListener('abort', cleanup);
      };
      signal.addEventListener('abort', cleanup, { once: true });
      return cleanup;
    },
  });

  api.commands.applicationRibbon.collectTab
    .after(api.commands.systemCommands.toggleExternalSearches)
    .surfaceCommands(toggle);

  void api.initializationComplete().then(
    () => startSessionPolling(api),
    (error: Error) =>
      console.error('Watched Queries could not initialize session monitoring.', error)
  );
}

function startSessionPolling(api: Awaited<ReturnType<NotebookStatic['getEntryPointApi']>>) {
  let running = false;
  const poll = async () => {
    if (running) {
      return;
    }
    let releaseLock: (() => void) | undefined;
    try {
      releaseLock = tryAcquireSessionChartLock();
      if (!releaseLock) {
        return;
      }
      running = true;
      if (api.chart.records.size !== 0) {
        return;
      }
      let claim = await watchApi.claimSession();
      while (claim) {
        try {
          if (api.chart.records.size !== 0) {
            throw new Error('Session monitoring requires a dedicated empty chart.');
          }
          const results = await collectSessionResultsLocked(
            api,
            claim.watch.connectorId,
            claim.watch.serviceId,
            claim.watch.gatewayPayload
          );
          await watchApi.completeSession(claim.watch.id, claim.leaseToken, results);
        } catch (error) {
          const message = error instanceof Error ? error.message : 'The session check failed.';
          try {
            await watchApi.failSession(claim.watch.id, claim.leaseToken, message);
          } catch (failureError) {
            console.error('Watched Queries could not record a failed session check.', failureError);
          }
          console.error('Watched Queries session check failed.', error);
          return;
        }
        claim = await watchApi.claimSession();
      }
    } catch (error) {
      console.error('Watched Queries could not claim a session check.', error);
    } finally {
      running = false;
      releaseLock?.();
    }
  };
  void poll();
  window.setInterval(() => void poll(), 15_000);
}

main();
