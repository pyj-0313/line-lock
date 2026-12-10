import { request } from './api.js';

// 서버가 주는 상태 값 -> 화면에 보여줄 글자 (모르는 값이 오면 원래 글자를 그대로 보여줌)
const STATUS_LABELS = {
    CONFIRMED: '확정',
    COMPLETED: '완료',
    CANCELLED: '취소',
};

// 한 번에 가져올 개수 (서버의 최대값은 50)
const PAGE_SIZE = 20;

const list = document.querySelector('#my-workorders-list');
const stateBox = document.querySelector('#my-workorders-state');
const stateText = document.querySelector('#my-workorders-state-text');
const retryButton = document.querySelector('#my-workorders-retry');
const pageRoot = document.querySelector('#my-workorders-page');
const pager = document.querySelector('#my-workorders-pager');
const prevButton = document.querySelector('#my-workorders-prev');
const nextButton = document.querySelector('#my-workorders-next');
const pageInfo = document.querySelector('#my-workorders-page-info');

// 요청마다 번호를 매겨서, 늦게 도착한 이전 요청의 응답을 무시하기 위한 값
let requestSeq = 0;
// 지금 보고 있는(또는 불러오는 중인) 페이지. 0부터 시작
let currentPage = 0;

function showState(text, canRetry = false) {
    stateText.textContent = text;
    retryButton.hidden = !canRetry;
    stateBox.hidden = false;
}

// "2026-12-10T09:00:00" -> "12/10 09:00" (자정을 넘는 예약이 있어서 양쪽 모두 날짜를 보여줌)
function formatTime(isoDateTime) {
    return `${isoDateTime.slice(5, 10).replace('-', '/')} ${isoDateTime.slice(11, 16)}`;
}

// 서버 값은 textContent로만 넣음 (XSS 방지)
function createItem(workOrder) {
    const item = document.createElement('li');
    item.className = 'workorder-item';

    const equipment = document.createElement('strong');
    equipment.textContent = workOrder.equipmentNumber;

    const status = document.createElement('span');
    status.className = 'status-badge';
    status.dataset.status = workOrder.status;
    status.textContent = STATUS_LABELS[workOrder.status] ?? workOrder.status;

    const time = document.createElement('span');
    time.textContent = `${formatTime(workOrder.startTime)} ~ ${formatTime(workOrder.endTime)}`;

    const description = document.createElement('p');
    description.className = 'workorder-description';
    description.textContent = workOrder.description;

    item.append(equipment, status, time, description);
    return item;
}

// 서버가 알려준 페이지 정보로 이동 영역을 갱신 (페이지가 1개 이하이면 숨김)
function showPager(result) {
    pager.hidden = result.totalPages <= 1;
    pageInfo.textContent = `${result.page + 1} / ${result.totalPages} 페이지 (전체 ${result.totalElements}건)`;
    prevButton.disabled = result.page === 0;
    nextButton.disabled = result.page >= result.totalPages - 1;
}

// 이전/다음: 새 페이지를 불러오고, 긴 목록의 중간에서 눌러도 맨 위부터 보이게 함
function goToPage(page) {
    loadMyWorkorders(page);
    pageRoot.scrollIntoView();
}

export async function loadMyWorkorders(page = 0) {
    const seq = ++requestSeq;
    currentPage = page;

    list.replaceChildren();
    pager.hidden = true;
    showState('불러오는 중입니다...');

    try {
        const result = await request(`/api/workorders/mine?page=${page}&size=${PAGE_SIZE}`);
        // 기다리는 사이 다시 불러오거나 화면을 떠났다면 이 응답은 버림
        if (seq !== requestSeq) {
            return;
        }
        list.replaceChildren(...result.content.map(createItem));
        showPager(result);

        if (result.content.length === 0) {
            showState('예약한 작업지시가 없습니다.');
        } else {
            stateBox.hidden = true;
        }
    } catch (error) {
        // 로그인 만료는 api.js가 알리고 main.js가 로그인 화면으로 바꿈
        if (seq !== requestSeq || error.code === 'UNAUTHORIZED') {
            return;
        }
        showState(error.message, true);
    }
}

// 로그아웃할 때: 아직 오지 않은 응답이 나중에 화면을 바꾸지 않게 무효화
export function clearMyWorkorders() {
    requestSeq++;
    currentPage = 0;
    list.replaceChildren();
    pager.hidden = true;
    stateBox.hidden = true;
}

// 이벤트 객체가 page로 넘어가지 않게 화살표 함수로 감싸고, 실패한 바로 그 페이지를 다시 불러옴
retryButton.addEventListener('click', () => loadMyWorkorders(currentPage));
prevButton.addEventListener('click', () => goToPage(currentPage - 1));
nextButton.addEventListener('click', () => goToPage(currentPage + 1));