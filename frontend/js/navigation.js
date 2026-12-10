// 화면 이름 -> 그 화면의 요소와, 그 화면에서 강조할 사이드바 메뉴
// 예약 화면은 자기 메뉴가 없어서, 거기로 들어온 "설비 목록" 메뉴를 그대로 강조함
const navEquipments = document.querySelector('#nav-equipments');
const navMyWorkorders = document.querySelector('#nav-my-workorders');

const pages = {
    equipments: {
        element: document.querySelector('#equipment-page'),
        link: navEquipments,
    },
    reservation: {
        element: document.querySelector('#reservation-page'),
        link: navEquipments,
    },
    'my-workorders': {
        element: document.querySelector('#my-workorders-page'),
        link: navMyWorkorders,
    },
};

const links = [navEquipments, navMyWorkorders];

// 화면을 바꾸는 유일한 곳: 고른 화면만 보이고, 나머지는 모두 숨김
export function showPage(name) {
    const current = pages[name];

    for (const page of Object.values(pages)) {
        page.element.hidden = page !== current;
    }
    for (const link of links) {
        if (link === current.link) {
            link.setAttribute('aria-current', 'page');
        } else {
            link.removeAttribute('aria-current');
        }
    }
}