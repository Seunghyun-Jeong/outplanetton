// 채팅방 날짜 구분선의 계산. 화면 없이 테스트할 수 있게 DOM을 쓰지 않는다
(function () {
  'use strict';

  const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토'];

  // 메시지 시각(React ChatRoomPage의 timeShort)과 같이 Date로 읽어야 시각과 구분선의 날짜가 어긋나지 않는다
  function dayKey(createdAt) {
    return new Date(createdAt).toDateString();
  }

  /** 시간순 createdAt 목록에서 앞에 날짜 구분선이 들어갈 위치들 */
  function dayStarts(createdAts) {
    const starts = [];
    createdAts.forEach((at, i) => {
      if (i === 0 || dayKey(at) !== dayKey(createdAts[i - 1])) starts.push(i);
    });
    return starts;
  }

  // "오늘", "어제"는 쓰지 않는다. 채팅방을 켜 둔 채 자정을 넘기면 틀린 말이 된다
  function dayLabel(createdAt, now) {
    const d = new Date(createdAt);
    const year = d.getFullYear() === now.getFullYear() ? '' : d.getFullYear() + '년 ';
    return `${year}${d.getMonth() + 1}월 ${d.getDate()}일 ${WEEKDAYS[d.getDay()]}요일`;
  }

  // 서버의 (createdAt, id) 정렬과 같은 순서. Date는 마이크로초를 버리므로 문자열로 비교한다.
  // LocalDateTime 문자열에서 생략되는 초와 소수 자리는 0이라, 짧은 쪽이 앞서는 문자열 순서와 일치한다
  function compareSent(a, b) {
    if (a.createdAt !== b.createdAt) return a.createdAt < b.createdAt ? -1 : 1;
    return a.id - b.id;
  }

  window.chatDays = { dayStarts, dayLabel, compareSent };
})();
