import { request } from './api.js';
import { setStateIcon, errorIconKind } from './state-icon.js';

// 서버가 주는 상태 값 -> 화면에 보여줄 글자
const STATUS_LABELS = {
    IDLE: '대기',
    RUNNING: '가동',
    MAINTENANCE: '점검',
};

// 상태별 한 줄 안내. 가동 중이어도 나중 시간은 예약할 수 있어서(예약하기 버튼이 있음) 그 점을 함께 알림
const STATUS_MESSAGES = {
    IDLE: '예약 가능합니다.',
    RUNNING: '현재 사용 중입니다. 이후 시간은 예약할 수 있습니다.',
    MAINTENANCE: '점검 중입니다.',
};

// 설비 그림은 4장이라 id를 4로 나눈 나머지로 돌려 씀 (같은 설비는 새로고침해도 같은 그림)
const IMAGE_COUNT = 4;

const list = document.querySelector('#equipment-list');
const refreshButton = document.querySelector('#refresh-button');
const stateBox = document.querySelector('#equipment-state');
const stateIcon = document.querySelector('#equipment-state-icon');
const stateText = document.querySelector('#equipment-state-text');
const retryButton = document.querySelector('#retry-button');

//목록 자리에 안내를 보여줌. 다시 시도 버튼은 실패했을 때만 필요
function showState(iconKind, text, canRetry = false) {
    setStateIcon(stateIcon, iconKind);
    stateText.textContent = text;
    retryButton.hidden = !canRetry;
    stateBox.hidden = false;
}

// 설비 하나를 카드 요소로 만듦
// 서버 값은 innerHTML이 아니라 textContent로 넣어서, 값에 HTML이 섞여도 실행되지 않음(XSS 방지)
function createCard(equipment) {
    const card = document.createElement('li');
    card.className = 'equipment-card';

    // 꾸밈용 그림이라 alt를 비움 (스크린 리더는 아래의 설비 번호만 읽음)
    const image = document.createElement('img');
    image.className = 'equipment-image';
    image.src = `images/equipment-${(equipment.id % IMAGE_COUNT) + 1}.webp`;
    image.alt = '';
    image.width = 400;
    image.height = 400;
    image.loading = 'lazy';

    const number = document.createElement('strong');
    number.textContent = equipment.equipmentNumber;

    const status = document.createElement('span');
    status.className = 'status-badge';
    status.dataset.status = equipment.status;
    status.textContent = STATUS_LABELS[equipment.status] ?? equipment.status;

    card.append(image, number, status);
    // 모르는 상태 값이 오면 안내 없이 배지의 원래 글자만 보여줌
    if (STATUS_MESSAGES[equipment.status]) {
        const message = document.createElement('p');
        message.className = 'equipment-message';
        message.textContent = STATUS_MESSAGES[equipment.status];
        card.append(message);
    }
    // 점검 중인 설비만 예약할 수 없음 (가동 중이어도 나중 시간은 예약할 수 있어서, 서버가 시간까지 보고 판단함)
    if (equipment.status !== 'MAINTENANCE') {
        const reserveButton = document.createElement('button');
        reserveButton.type = 'button';
        reserveButton.className = 'reserve-button';
        reserveButton.textContent = '예약하기';
        reserveButton.addEventListener('click', () => {
            window.dispatchEvent(new CustomEvent('equipment:reserve', { detail: equipment }));
        });
        card.append(reserveButton);
    }
    return card;
}

export async function loadEquipments() {
    list.replaceChildren();
    showState('loading', '정보를 불러오는 중입니다.');
    refreshButton.disabled = true;

    try {
        const equipments = await request('/api/equipments');
        // 기존 카드를 모두 지우고 새 카드로 바꿈 (새로고침해도 중복으로 쌓이지 않음)
        list.replaceChildren(...equipments.map(createCard));

        if (equipments.length === 0) {
            showState('empty', '등록된 설비가 없습니다.');
        } else {
            stateBox.hidden = true;
        }
    } catch (error) {
        // 로그인 만료는 api.js가 알리고 main.js가 로그인 화면으로 바꿈
        if (error.code === 'UNAUTHORIZED') {
            return;
        }
        showState(errorIconKind(error), error.message, true);
    } finally {
        refreshButton.disabled = false;
    }
}

export function clearEquipments() {
    list.replaceChildren();
    stateBox.hidden = true;
}
refreshButton.addEventListener('click', loadEquipments);
retryButton.addEventListener('click', loadEquipments);