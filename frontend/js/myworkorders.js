import { request } from './api.js';
import { setStateIcon, errorIconKind } from './state-icon.js';

// 서버가 주는 상태 값 -> 화면에 보여줄 글자 (모르는 값이 오면 원래 글자를 그대로 보여줌)
const STATUS_LABELS = {
    CONFIRMED: '확정',
    COMPLETED: '완료',
    CANCELLED: '취소',
};

// 탭별 빈 목록 안내 (빈 문자열 키가 "전체")
const EMPTY_MESSAGES = {
    '': '예약한 작업지시가 없습니다.',
    CONFIRMED: '확정된 작업지시가 없습니다.',
    COMPLETED: '완료한 작업지시가 없습니다.',
    CANCELLED: '취소한 작업지시가 없습니다.',
};

// 한 번에 가져올 개수 (서버의 최대값은 50)
const PAGE_SIZE = 20;

// 동작별 설정: 처리 함수 하나로 취소와 종료를 모두 다룸
// 동작 이름(cancel, complete)은 서버 주소의 마지막 부분과 같음
// staleCode: 화면이 보여준 상태와 서버의 실제 상태가 달라졌다는 뜻의 에러 코드
const ACTIONS = {
    cancel: {
        label: '예약 취소',
        confirmText: '이 예약을 취소할까요?',
        doneText: '예약을 취소했습니다.',
        staleCode: 'WORK_ORDER_NOT_CANCELLABLE',
    },
    complete: {
        label: '작업 종료',
        confirmText: '지금 작업을 종료할까요? 남은 시간은 다른 사람이 예약할 수 있게 됩니다.',
        doneText: '작업을 종료했습니다.',
        staleCode: 'WORK_ORDER_NOT_COMPLETABLE',
    },
};

const list = document.querySelector('#my-workorders-list');
const stateBox = document.querySelector('#my-workorders-state');
const stateIcon = document.querySelector('#my-workorders-state-icon');
const stateText = document.querySelector('#my-workorders-state-text');
const retryButton = document.querySelector('#my-workorders-retry');
const pageRoot = document.querySelector('#my-workorders-page');
const pager = document.querySelector('#my-workorders-pager');
const prevButton = document.querySelector('#my-workorders-prev');
const nextButton = document.querySelector('#my-workorders-next');
const pageInfo = document.querySelector('#my-workorders-page-info');
const notice = document.querySelector('#my-workorders-notice');
const errorMessage = document.querySelector('#my-workorders-error');
const filter = document.querySelector('#my-workorders-filter');
const filterTabs = filter.querySelectorAll('.filter-tab');

// 요청마다 번호를 매겨서, 늦게 도착한 이전 요청의 응답을 무시하기 위한 값
let requestSeq = 0;
// 지금 보고 있는(또는 불러오는 중인) 페이지. 0부터 시작
let currentPage = 0;
// 지금 고른 상태 탭. 빈 문자열이면 전체. 다시 시도, 이전/다음, 취소 뒤 새로고침도 이 값을 그대로 씀
let currentStatus = '';

function clearMessages() {
    notice.hidden = true;
    errorMessage.textContent = '';
}

function showNotice(text) {
    notice.textContent = text;
    notice.hidden = false;
}

function showError(text) {
    errorMessage.textContent = text;
}

function showState(iconKind, text, canRetry = false) {
    setStateIcon(stateIcon, iconKind);
    stateText.textContent = text;
    retryButton.hidden = !canRetry;
    stateBox.hidden = false;
}

// "2026-12-10T09:00:00" -> "12/10 09:00" (자정을 넘는 예약이 있어서 양쪽 모두 날짜를 보여줌)
function formatTime(isoDateTime) {
    return `${isoDateTime.slice(5, 10).replace('-', '/')} ${isoDateTime.slice(11, 16)}`;
}

// 이 예약에 보여줄 버튼: 취소는 시작 전, 종료는 사용 중인 확정 예약에만 (서버의 규칙과 같음)
// 서버는 시간대 없는 시각을 주므로 브라우저의 지역 시간(한국)으로 읽음. 최종 판단은 항상 서버가 함(409)
function availableAction(workOrder) {
    if (workOrder.status !== 'CONFIRMED') {
        return null;
    }
    const now = new Date();
    if (now < new Date(workOrder.startTime)) {
        return 'cancel';
    }
    if (now < new Date(workOrder.endTime)) {
        return 'complete';
    }
    return null;
}

function createActionButton(workOrder, actionName) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'button-secondary workorder-action';
    button.textContent = ACTIONS[actionName].label;
    button.addEventListener('click', () => runAction(workOrder, actionName, button));
    return button;
}

async function runAction(workOrder, actionName, button) {
    const action = ACTIONS[actionName];
    if (!window.confirm(action.confirmText)) {
        return;
    }
    clearMessages();
    button.disabled = true; // 응답이 오기 전에 한 번 더 누르는 것을 막음

    try {
        await request(`/api/workorders/${workOrder.id}/${actionName}`, { method: 'POST' });
        showNotice(action.doneText);
        loadMyWorkorders(currentPage); // 보고 있던 페이지를 다시 불러옴
    } catch (error) {
        // 로그인 만료는 api.js가 알리고 main.js가 로그인 화면으로 바꿈
        if (error.code === 'UNAUTHORIZED') {
            return;
        }
        if (error.code === action.staleCode) {
            // 화면을 연 사이에 시간이 지났거나 다른 곳에서 먼저 바뀐 경우: 최신 상태를 다시 보여줌
            showError(`${error.message} 목록을 새로 불러왔습니다.`);
            loadMyWorkorders(currentPage);
            return;
        }
        showError(error.message);
        button.disabled = false; // 목록을 다시 불러오지 않으니 다시 누를 수 있게 함
    }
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

    item.append(equipment, status, time);
    const action = availableAction(workOrder);
    if (action) {
        item.append(createActionButton(workOrder, action));
    }
    item.append(description);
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
    clearMessages();
    loadMyWorkorders(page);
    pageRoot.scrollIntoView();
}

// 탭의 선택 표시를 지금 상태에 맞춤 (고른 탭만 aria-pressed="true")
function showSelectedTab() {
    filterTabs.forEach((tab) => {
        tab.setAttribute('aria-pressed', String(tab.dataset.status ===
            currentStatus));
    });
}

// 전체 탭으로 되돌림 (메뉴로 들어올 때, 로그아웃할 때)
function resetFilter() {
    currentStatus = '';
    showSelectedTab();
}

export async function loadMyWorkorders(page = 0) {
    const seq = ++requestSeq;
    currentPage = page;

    list.replaceChildren();
    pager.hidden = true;
    showState('loading', '정보를 불러오는 중입니다.');

    try {
        const statusQuery = currentStatus ? `&status=${currentStatus}` : '';
        const result = await request(`/api/workorders/mine?page=${page}&size=${PAGE_SIZE}${statusQuery}`);
        // 기다리는 사이 다시 불러오거나 화면을 떠났다면 이 응답은 버림
        if (seq !== requestSeq) {
            return;
        }
        // 보던 페이지가 사라졌으면(마지막 항목을 취소한 경우 등) 남아 있는 마지막 페이지를 다시 불러옴
        // totalPages가 0이면 항목이 아예 없는 것이라 아래의 빈 목록 안내로 넘어감
        if (result.totalPages > 0 && page >= result.totalPages) {
            return loadMyWorkorders(result.totalPages - 1);
        }
        list.replaceChildren(...result.content.map(createItem));
        showPager(result);

        if (result.content.length === 0) {
            showState('empty', EMPTY_MESSAGES[currentStatus]);
        } else {
            stateBox.hidden = true;
        }
    } catch (error) {
        // 로그인 만료는 api.js가 알리고 main.js가 로그인 화면으로 바꿈
        if (seq !== requestSeq || error.code === 'UNAUTHORIZED') {
            return;
        }
        showState(errorIconKind(error), error.message, true);
    }
}

// 로그아웃할 때: 아직 오지 않은 응답이 나중에 화면을 바꾸지 않게 무효화
export function clearMyWorkorders() {
    requestSeq++;
    currentPage = 0;
    resetFilter();
    list.replaceChildren();
    pager.hidden = true;
    stateBox.hidden = true;
    clearMessages();
}

// 메뉴로 들어올 때: 이전 안내를 지우고 첫 페이지부터 보여줌
export function openMyWorkorders() {
    clearMessages();
    resetFilter();
    loadMyWorkorders();
}

// 이벤트 객체가 page로 넘어가지 않게 화살표 함수로 감싸고, 실패한 바로 그 페이지를 다시 불러옴
retryButton.addEventListener('click', () => loadMyWorkorders(currentPage));
prevButton.addEventListener('click', () => goToPage(currentPage - 1));
nextButton.addEventListener('click', () => goToPage(currentPage + 1));

// 탭 네 개에 따로 붙이지 않고 묶음 하나에 붙여서, 눌린 탭은 closest로 찾음
filter.addEventListener('click', (event) => {
    const tab = event.target.closest('.filter-tab');
    if (!tab || tab.dataset.status === currentStatus) {
        return; // 탭이 아닌 곳을 눌렀거나 이미 선택된 탭이면 아무것도 안 함
    }
    currentStatus = tab.dataset.status;
    showSelectedTab();
    clearMessages();
    loadMyWorkorders(0);
});