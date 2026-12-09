import { useCallback, useEffect, useRef, useState } from 'react';
import { Client } from '@stomp/stompjs';
import { createIdempotencyKey, getActiveBlackjackRound } from '@/lib/api';
import { useCasinoStore } from '@/store/useCasinoStore';

/**
 * Parses STOMP error payloads which may be JSON ({ error, message }) or plain text.
 * @param {string} body
 * @returns {string}
 */
function parseSocketErrorMessage(body) {
  if (!body || typeof body !== 'string') {
    return 'WebSocket error occurred.';
  }
  const trimmed = body.trim();
  if (!trimmed) {
    return 'WebSocket error occurred.';
  }
  try {
    const parsed = JSON.parse(trimmed);
    if (parsed && typeof parsed === 'object') {
      return parsed.error || parsed.message || trimmed;
    }
  } catch {
    // Plain-text error payload
  }
  return trimmed;
}

/**
 * STOMP-over-SockJS hook for real-time Blackjack round updates and actions.
 *
 * @param {{
 *   onRoundUpdate?: (roundView: object) => void,
 *   onSocketError?: (message: string) => void,
 * }} [options]
 */
export function useBlackjackSocket({ onRoundUpdate, onSocketError } = {}) {
  const [isConnected, setIsConnected] = useState(false);
  const clientRef = useRef(null);
  const onRoundUpdateRef = useRef(onRoundUpdate);
  const onSocketErrorRef = useRef(onSocketError);

  useEffect(() => {
    onRoundUpdateRef.current = onRoundUpdate;
  }, [onRoundUpdate]);

  useEffect(() => {
    onSocketErrorRef.current = onSocketError;
  }, [onSocketError]);

  useEffect(() => {
    let active = true;

    const wsProtocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const brokerURL = `${wsProtocol}//${window.location.host}/ws/casino`;

    const client = new Client({
      brokerURL,
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
      reconnectDelay: 3000,
      onConnect: () => {
        if (!active) return;
        setIsConnected(true);

        client.subscribe('/user/queue/blackjack', (message) => {
          if (!active || !message.body) return;
          try {
            const roundView = JSON.parse(message.body);
            onRoundUpdateRef.current?.(roundView);
          } catch {
            onSocketErrorRef.current?.('Failed to parse Blackjack round update.');
          }
        });

        client.subscribe('/user/queue/errors', (message) => {
          if (!active) return;
          const errorMessage = parseSocketErrorMessage(message.body);
          onSocketErrorRef.current?.(errorMessage);
        });

        // Reconnect recovery: sync any active round and balance from REST
        getActiveBlackjackRound()
          .then((round) => {
            if (active && round) {
              onRoundUpdateRef.current?.(round);
            }
          })
          .catch(() => {
            // Ignore recovery fetch failures; user can still refresh or act via REST
          });

        useCasinoStore
          .getState()
          .refreshBalance()
          .catch(() => {
            // Ignore balance refresh failure on connect
          });
      },
      onDisconnect: () => {
        if (active) {
          setIsConnected(false);
        }
      },
      onWebSocketClose: () => {
        if (active) {
          setIsConnected(false);
        }
      },
      onStompError: (frame) => {
        if (!active) return;
        const msg =
          frame?.headers?.message ||
          parseSocketErrorMessage(frame?.body) ||
          'STOMP connection error.';
        onSocketErrorRef.current?.(msg);
      },
    });

    clientRef.current = client;
    client.activate();

    return () => {
      active = false;
      setIsConnected(false);
      clientRef.current = null;
      client.deactivate();
    };
  }, []);

  const sendAction = useCallback((roundId, action) => {
    const client = clientRef.current;
    if (!client || !client.connected) {
      return false;
    }

    const idempotencyKey = createIdempotencyKey();
    client.publish({
      destination: '/app/games/blackjack/action',
      headers: {
        'Idempotency-Key': idempotencyKey,
      },
      body: JSON.stringify({
        roundId,
        action,
        idempotencyKey,
      }),
    });
    return true;
  }, []);

  return {
    isConnected,
    sendAction,
  };
}

export default useBlackjackSocket;
