import { getToolViewApi, toolview } from '@i2analyze/notebook-sdk';
import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';

import { watchApi } from './api';
import { EditWatch } from './EditWatch';
import { NewWatch } from './NewWatch';
import type { Watch, WatchConfig } from './types';
import { WatchDetail } from './WatchDetail';
import { WatchList } from './WatchList';

const ToolViewApiContext = createContext<toolview.IToolViewApi | undefined>(undefined);

export function useToolViewApi(): toolview.IToolViewApi {
  const api = useContext(ToolViewApiContext);
  if (!api) {
    throw new Error('The tool view API is not available.');
  }
  return api;
}

type View =
  | { kind: 'detail'; id: string }
  | { kind: 'edit'; watch: Watch }
  | { kind: 'new' }
  | { kind: 'none' };

export function App() {
  const [api, setApi] = useState<toolview.IToolViewApi>();
  const [config, setConfig] = useState<WatchConfig>();
  const [watches, setWatches] = useState<Watch[]>();
  const [error, setError] = useState<string>();
  const [view, setView] = useState<View>({ kind: 'none' });
  const [selectionVersion, setSelectionVersion] = useState(0);
  const refreshVersion = useRef(0);

  useEffect(() => {
    getToolViewApi().then(setApi, (e: Error) => setError(e.message));
    watchApi.config().then(setConfig, (e: Error) => setError(e.message));
  }, []);

  const refresh = useCallback(async () => {
    const version = ++refreshVersion.current;
    try {
      const list = await watchApi.list();
      if (version === refreshVersion.current) {
        setWatches(list);
        setError(undefined);
      }
      return list;
    } catch (e) {
      if (version === refreshVersion.current) {
        setError((e as Error).message);
      }
      return undefined;
    }
  }, []);

  const refreshAfterWatchChange = useCallback(() => {
    void refresh();
  }, [refresh]);

  useEffect(() => {
    void refresh();
    let polling = false;
    const timer = window.setInterval(() => {
      if (!polling) {
        polling = true;
        void refresh().finally(() => {
          polling = false;
        });
      }
    }, 15_000);
    return () => {
      window.clearInterval(timer);
      refreshVersion.current++;
    };
  }, [refresh]);

  // Show the first watch when the list first loads, or the new watch form when there are none.
  useEffect(() => {
    if (watches && view.kind === 'none') {
      setView(watches.length ? { kind: 'detail', id: watches[0].id } : { kind: 'new' });
    }
  }, [watches, view.kind]);

  if (!api || !config) {
    return <div className="tv-message">{error ?? 'Loading…'}</div>;
  }

  return (
    <ToolViewApiContext.Provider value={api}>
      <div className="tv-layout">
        <WatchList
          watches={watches}
          error={error}
          selectedId={view.kind === 'detail' ? view.id : undefined}
          onSelect={(id) => {
            setSelectionVersion((version) => version + 1);
            setView({ kind: 'detail', id });
          }}
          onNew={() => setView({ kind: 'new' })}
          onRefresh={() => void refresh()}
        />
        <main className="tv-main">
          {view.kind === 'detail' && (
            <WatchDetail
              key={view.id}
              id={view.id}
              selectionVersion={selectionVersion}
              onChanged={refreshAfterWatchChange}
              onEdit={(watch) => setView({ kind: 'edit', watch })}
              onDeleted={async () => {
                const list = await refresh();
                setView(list?.length ? { kind: 'detail', id: list[0].id } : { kind: 'new' });
              }}
            />
          )}
          {view.kind === 'edit' && (
            <EditWatch
              watch={view.watch}
              config={config}
              onCancel={() => setView({ kind: 'detail', id: view.watch.id })}
              onSaved={async (watch) => {
                await refresh();
                setView({ kind: 'detail', id: watch.id });
              }}
            />
          )}
          {view.kind === 'new' && (
            <NewWatch
              config={config}
              onCancel={() =>
                setView(watches?.length ? { kind: 'detail', id: watches[0].id } : { kind: 'none' })
              }
              onSaved={async (watch) => {
                await refresh();
                setView({ kind: 'detail', id: watch.id });
              }}
            />
          )}
        </main>
      </div>
    </ToolViewApiContext.Provider>
  );
}
