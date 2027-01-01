// 푸시 WebSocket(/ws) 연결의 주인. Thymeleaf의 chat.js와 React의 PushProvider가 같이 쓴다.
(function () {
  'use strict';

  /*
   * 서버는 30초마다 하트비트를 보낸다.
   * 한동안 아무것도 오지 않으면 연결이 실제로는 죽은 것이므로 직접 닫는다.
   * 닫아야 onclose 가 불려 재연결이 시작되고, 그 사이 폴링도 다시 돈다.
   * (브라우저가 연결을 살아 있다고 잘못 믿는 동안에는 폴링도 멈춰 있다)
   */
  const SERVER_SILENCE_LIMIT_MS = 100000;

  /** onMessage는 ping을 뺀 메시지를 받고, onReconnect는 끊겼다가 다시 연결됐을 때 불린다 */
  window.connectPushSocket = function ({ onMessage, onReconnect }) {
    let socket = null;
    let retry = null;
    let closed = false;             // close()를 부른 뒤에는 다시 연결하지 않는다
    let hasConnectedBefore = false; // 최초 연결과 재연결을 구분한다
    let lastServerContact = 0;      // 서버에서 마지막으로 뭔가 받은 시각

    const silenceCheck = setInterval(() => {
      if (!isOpen() || lastServerContact === 0) return;
      if (Date.now() - lastServerContact > SERVER_SILENCE_LIMIT_MS) {
        socket.close();
      }
    }, 30000);

    function isOpen() {
      return socket !== null && socket.readyState === WebSocket.OPEN;
    }

    function connect() {
      const protocol = location.protocol === 'https:' ? 'wss://' : 'ws://';
      try {
        socket = new WebSocket(protocol + location.host + '/ws');
      } catch (e) {
        return;
      }

      socket.onopen = () => {
        // 최초 연결 때는 페이지 로드가 이미 최신 데이터를 가져왔으므로 건너뛴다.
        // 재연결이라면 끊겨 있던 동안의 변경(수정, 삭제, 읽음)을 놓쳤을 수 있어 따라잡는다.
        if (hasConnectedBefore) onReconnect();
        hasConnectedBefore = true;
        lastServerContact = Date.now();
      };

      socket.onmessage = (event) => {
        let data;
        try {
          data = JSON.parse(event.data);
        } catch (e) {
          return;
        }
        lastServerContact = Date.now();

        // 하트비트: 서버가 살아 있는지 확인하는 신호이므로 바로 답한다
        if (data.type === 'ping') {
          try { socket.send('{"type":"pong"}'); } catch (e) { /* 곧 끊길 소켓이다 */ }
          return;
        }
        onMessage(data);
      };

      // 끊기면 잠시 후 다시 연결한다 (그 동안은 폴링이 메꾼다)
      socket.onclose = () => {
        socket = null;
        if (!closed) retry = setTimeout(connect, 3000);
      };
    }

    connect();

    return {
      isOpen,
      close() {
        closed = true;
        clearTimeout(retry);
        clearInterval(silenceCheck);
        if (socket) socket.close();
      }
    };
  };
})();
