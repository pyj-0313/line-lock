import { request } from './api.js';

// 서버가 주는 상태 값 -> 화면에 보여줄 글자
const STATUS_LABELS = {
    IDLE: '대기',
    RUNNING: '가동',
    MAINTENANCE: '점검',
};

const list = document.querySelector('#equipment-list');
const refreshButton = document.querySelector('#refresh-button');

// 설비 하나를 카드 요소로 만듦
// 서버 값은 innerHTML이 아니라 textContent로 넣어서, 값에 HTML이 섞여도 실행되지 않음(XSS 방지)
function createCard(equipment) {
    const card = document.createElement('li');
    card.className = 'equipment-card';

    const number = document.createElement('strong');
    number.textContent = equipment.equipmentNumber;

    const status = document.createElement('span');
    status.className = 'status-badge';
    status.dataset.status = equipment.status;
    status.textContent = STATUS_LABELS[equipment.status] ?? equipment.status;

    card.append(number, status);
    return card;
}

export async function loadEquipments() {
    const equipments = await request('/api/equipments');
    //기존 카드를 모두 지우고 새 카드로 바꿈 (새로고침해도 중복으로 쌓이지 않음)
    list.replaceChildren(...equipments.map(createCard));
}

export function clearEquipments() {
    list.replaceChildren();
}

refreshButton.addEventListener('click', loadEquipments);