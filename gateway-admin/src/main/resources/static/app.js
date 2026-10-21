/**
 * GateWave Admin — Vue 3 SPA（全新实现）
 *
 * 数据流：
 * - 登录换取 JWT，存 localStorage，后续请求自动携带 Authorization
 * - 所有列表型页面进入时加载、变更后立即重载（无需手动刷新页面）
 * - 仪表盘 / 服务发现支持自动刷新开关
 * - 路由/实例的保存操作自动触发"发布"，保证 Redis 中的网关配置即时生效
 */

const { createApp, ref, reactive } = Vue;

const TOKEN_KEY = 'gw_admin_token';
const USER_KEY = 'gw_admin_user';

createApp({
    setup() {
        // ==================== 公共：toast ====================
        const toast = reactive({ show: false, type: 'success', message: '' });
        let toastTimer = null;
        function notify(message, type = 'success') {
            toast.show = true;
            toast.type = type;
            toast.message = message;
            clearTimeout(toastTimer);
            toastTimer = setTimeout(() => { toast.show = false; }, 2600);
        }

        // ==================== 公共：API 封装 ====================
        function headers(json) {
            const h = { 'Authorization': 'Bearer ' + (localStorage.getItem(TOKEN_KEY) || '') };
            if (json) h['Content-Type'] = 'application/json';
            return h;
        }

        async function api(path, { method = 'GET', body } = {}) {
            const res = await fetch(path, {
                method,
                headers: headers(!!body),
                body: body !== undefined ? JSON.stringify(body) : undefined,
            });
            let payload = null;
            try { payload = await res.json(); } catch { /* 非 JSON 响应 */ }

            if (res.status === 401 && !path.startsWith('/api/auth/login')) {
                forceLogout('登录已过期，请重新登录');
                throw new Error('未授权');
            }
            const message = payload?.message || `请求失败（HTTP ${res.status}）`;
            if (!res.ok) throw new Error(message);
            if (!payload || payload.code !== 200) throw new Error(message);
            return payload.data;
        }

        function fmtPct(v) {
            return (v ?? 0).toFixed(2) + '%';
        }

        // ==================== 页面路由 ====================
        const page = ref('dashboard');

        function go(next) {
            page.value = next;
            stopTimers();
            switch (next) {
                case 'dashboard': startDashboardRefresh(true); break;
                case 'routes': loadRoutes().catch(() => {}); break;
                case 'discovery': startDiscoveryRefresh(true); break;
                case 'users': loadUsers().catch(() => {}); break;
            }
        }

        function stopTimers() {
            if (dashboardTimerId) { clearInterval(dashboardTimerId); dashboardTimerId = null; }
            if (discoveryTimerId) { clearInterval(discoveryTimerId); discoveryTimerId = null; }
        }

        // ==================== 登录 ====================
        const token = ref(localStorage.getItem(TOKEN_KEY) || '');
        const currentUser = ref(localStorage.getItem(USER_KEY) || '');
        const loggedIn = ref(!!token.value);
        const loginForm = reactive({ username: 'admin', password: '' });
        const loginLoading = ref(false);
        const loginError = ref('');

        async function doLogin() {
            loginError.value = '';
            loginLoading.value = true;
            try {
                const data = await api('/api/auth/login', {
                    method: 'POST',
                    body: { username: loginForm.username.trim(), password: loginForm.password },
                });
                token.value = data.token;
                currentUser.value = data.username;
                localStorage.setItem(TOKEN_KEY, data.token);
                localStorage.setItem(USER_KEY, data.username);
                loggedIn.value = true;
                loginForm.password = '';
                notify('登录成功');
                go('dashboard');
            } catch (e) {
                loginError.value = e.message || '登录失败';
            } finally {
                loginLoading.value = false;
            }
        }

        function forceLogout(message) {
            loggedIn.value = false;
            token.value = '';
            currentUser.value = '';
            localStorage.removeItem(TOKEN_KEY);
            localStorage.removeItem(USER_KEY);
            stopTimers();
            if (message) notify(message, 'error');
        }

        function doLogout() {
            stopTimers();
            loggedIn.value = false;
            token.value = '';
            currentUser.value = '';
            localStorage.removeItem(TOKEN_KEY);
            localStorage.removeItem(USER_KEY);
        }

        // ==================== 仪表盘 ====================
        const overview = ref({});
        const metrics = ref({ global: {}, routes: [] });
        let dashboardTimerId = null;

        async function loadDashboard() {
            const [ov, mt] = await Promise.all([
                api('/api/admin/dashboard/overview'),
                api('/api/admin/metrics'),
            ]);
            overview.value = ov || {};
            metrics.value = mt && (mt.global || mt.routes) ? mt : { global: {}, routes: [] };
        }

        function startDashboardRefresh(immediate = false) {
            if (immediate) loadDashboard().catch(() => {});
            if (dashboardTimerId) return;
            dashboardTimerId = setInterval(() => loadDashboard().catch(() => {}), 10000);
        }

        function toggleDashboardRefresh() {
            if (dashboardTimerId) {
                clearInterval(dashboardTimerId);
                dashboardTimerId = null;
            } else if (page.value === 'dashboard') {
                startDashboardRefresh(true);
            }
        }

        async function publishRoutes() {
            try {
                await api('/api/admin/routes/publish', { method: 'POST' });
                notify('路由配置已发布到网关');
                if (page.value === 'dashboard') loadDashboard().catch(() => {});
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        // ==================== 路由管理 ====================
        const routes = ref([]);
        const routeTotal = ref(0);
        const routePageNum = ref(1);
        const routePageSize = ref(10);
        const routeSearch = ref('');
        const routeEnabledFilter = ref('');
        const detailRoute = ref(null);

        async function loadRoutes() {
            const params = new URLSearchParams({
                pageNum: String(routePageNum.value),
                pageSize: String(routePageSize.value),
            });
            if (routeSearch.value.trim()) params.set('routeId', routeSearch.value.trim());
            if (routeEnabledFilter.value !== '') params.set('enabled', routeEnabledFilter.value);

            const data = await api('/api/admin/routes?' + params.toString());
            routes.value = data.records || [];
            routeTotal.value = data.total || 0;
        }

        function reloadRoutes() {
            routePageNum.value = 1;
            loadRoutes().catch(() => {});
        }

        async function toggleRoute(route) {
            try {
                await api(`/api/admin/routes/${route.id}/toggle?enabled=${!route.enabled}`, { method: 'PATCH' });
                notify(`路由 ${route.routeId} 已${route.enabled ? '禁用' : '启用'}`);
                api('/api/admin/routes/publish', { method: 'POST' }).catch(() => {});
                if (page.value === 'routeDetail' && detailRoute.value?.id === route.id) {
                    detailRoute.value = await api(`/api/admin/routes/${route.id}`);
                } else {
                    await loadRoutes();
                }
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        async function deleteRoute(route) {
            if (!confirm(`确认删除路由 ${route.routeId}？其静态实例将一并删除。`)) return;
            try {
                await api(`/api/admin/routes/${route.id}`, { method: 'DELETE' });
                notify(`路由 ${route.routeId} 已删除`);
                api('/api/admin/routes/publish', { method: 'POST' }).catch(() => {});
                await loadRoutes();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        async function openRouteDetail(route) {
            try {
                detailRoute.value = await api(`/api/admin/routes/${route.id}`);
                page.value = 'routeDetail';
                stopTimers();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        // ---------- 路由编辑弹窗 ----------
        const showRouteModal = ref(false);
        const editingRoute = ref(null);
        const routeForm = reactive({
            routeId: '', path: '', enabled: true, sortOrder: 0, limitRate: 0,
            circuitBreakerLimit: 50, authPathsStr: '', authMode: 'PASS_THROUGH',
            discoveryServiceId: '', description: '',
        });

        async function openRouteModal(route = null) {
            editingRoute.value = route;
            // 服务发现列表供绑定下拉框使用
            loadDiscoveryServices().catch(() => {});
            Object.assign(routeForm, {
                routeId: route?.routeId ?? '',
                path: route?.path ?? '',
                enabled: route?.enabled ?? true,
                sortOrder: route?.sortOrder ?? 0,
                limitRate: route?.limitRate ?? 0,
                circuitBreakerLimit: route?.circuitBreakerLimit ?? 50,
                authPathsStr: route?.authPaths?.join(',') ?? '',
                authMode: route?.authMode ?? 'PASS_THROUGH',
                discoveryServiceId: route?.discoveryServiceId ?? '',
                description: route?.description ?? '',
            });
            showRouteModal.value = true;
        }

        function parseAuthPaths(str) {
            const list = (str || '').split(',').map(s => s.trim()).filter(Boolean);
            return list.length ? list : null;
        }

        async function saveRoute() {
            const payload = {
                routeId: routeForm.routeId.trim(),
                path: routeForm.path.trim(),
                enabled: routeForm.enabled,
                sortOrder: routeForm.sortOrder ?? 0,
                limitRate: routeForm.limitRate ?? 0,
                circuitBreakerLimit: routeForm.circuitBreakerLimit ?? 50,
                authPaths: parseAuthPaths(routeForm.authPathsStr),
                authMode: routeForm.authMode,
                discoveryServiceId: routeForm.discoveryServiceId || null,
                description: routeForm.description || null,
            };

            try {
                let saved;
                if (editingRoute.value) {
                    saved = await api(`/api/admin/routes/${editingRoute.value.id}`, { method: 'PUT', body: payload });
                    notify(`路由 ${payload.routeId} 已更新`);
                } else {
                    saved = await api('/api/admin/routes', { method: 'POST', body: payload });
                    notify(`路由 ${payload.routeId} 已创建`);
                }
                showRouteModal.value = false;
                // 保存即发布，保证网关尽快生效
                api('/api/admin/routes/publish', { method: 'POST' }).catch(() => {});
                // 依据当前所在页面刷新对应数据
                if (page.value === 'routeDetail' && editingRoute.value) {
                    detailRoute.value = saved;
                }
                await loadRoutes();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        // ==================== 实例管理 ====================
        const currentRoute = ref(null);
        const instances = ref([]);
        const showInstanceModal = ref(false);
        const editingInstance = ref(null);
        const instanceForm = reactive({
            instanceId: '', host: '127.0.0.1', port: 8080, weight: 100, scheme: 'http', healthy: true,
        });

        async function loadInstances() {
            if (!currentRoute.value) return;
            instances.value = (await api(`/api/admin/routes/${currentRoute.value.routeId}/instances`)) || [];
        }

        async function openInstances(route) {
            try {
                currentRoute.value = await api(`/api/admin/routes/${route.id}`);
                page.value = 'instances';
                stopTimers();
                await loadInstances();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        async function toggleInstanceHealth(inst) {
            try {
                await api(`/api/admin/instances/${inst.id}/health?healthy=${!inst.healthy}`, { method: 'PATCH' });
                notify(`实例 ${inst.instanceId} 已切换为${inst.healthy ? '不健康' : '健康'}`);
                api('/api/admin/routes/publish', { method: 'POST' }).catch(() => {});
                await loadInstances();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        async function deleteInstance(inst) {
            if (!confirm(`确认删除实例 ${inst.instanceId}？`)) return;
            try {
                await api(`/api/admin/instances/${inst.id}`, { method: 'DELETE' });
                notify(`实例 ${inst.instanceId} 已删除`);
                api('/api/admin/routes/publish', { method: 'POST' }).catch(() => {});
                await loadInstances();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        async function openInstanceModal(inst = null) {
            editingInstance.value = inst;
            Object.assign(instanceForm, {
                instanceId: inst?.instanceId ?? '',
                host: inst?.host ?? '127.0.0.1',
                port: inst?.port ?? 8080,
                weight: inst?.weight ?? 100,
                scheme: inst?.scheme ?? 'http',
                healthy: inst?.healthy ?? true,
            });
            showInstanceModal.value = true;
        }

        async function saveInstance() {
            const payload = {
                routeId: currentRoute.value.routeId,
                instanceId: instanceForm.instanceId.trim(),
                host: instanceForm.host.trim(),
                port: Number(instanceForm.port) || 0,
                weight: Number(instanceForm.weight) || 100,
                scheme: instanceForm.scheme,
                healthy: instanceForm.healthy,
            };
            try {
                if (editingInstance.value) {
                    await api(`/api/admin/instances/${editingInstance.value.id}`, { method: 'PUT', body: payload });
                    notify(`实例 ${payload.instanceId} 已更新`);
                } else {
                    await api('/api/admin/instances', { method: 'POST', body: payload });
                    notify(`实例 ${payload.instanceId} 已创建`);
                }
                showInstanceModal.value = false;
                api('/api/admin/routes/publish', { method: 'POST' }).catch(() => {});
                await loadInstances();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        // ==================== 服务发现 ====================
        const discoveryInfo = ref({});
        const discoveryServices = ref([]);
        let discoveryTimerId = null;

        async function loadDiscoveryServices() {
            discoveryServices.value = (await api('/api/admin/discovery/services')) || [];
        }

        async function loadDiscovery() {
            try {
                const [info, services] = await Promise.all([
                    api('/api/admin/discovery/info'),
                    api('/api/admin/discovery/services'),
                ]);
                discoveryInfo.value = info || {};
                discoveryServices.value = services || [];
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        function startDiscoveryRefresh(immediate = false) {
            if (immediate) loadDiscovery().catch(() => {});
            if (discoveryTimerId) return;
            discoveryTimerId = setInterval(() => loadDiscovery().catch(() => {}), 10000);
        }

        function toggleDiscoveryRefresh() {
            if (discoveryTimerId) {
                clearInterval(discoveryTimerId);
                discoveryTimerId = null;
            } else if (page.value === 'discovery') {
                startDiscoveryRefresh(true);
            }
        }

        /** 将 Nacos 服务绑定到新路由（打开路由弹窗预填） */
        function bindService(svc) {
            page.value = 'routes';
            editingRoute.value = null;
            loadDiscoveryServices().catch(() => {});
            Object.assign(routeForm, {
                routeId: svc.service,
                path: '',
                enabled: true,
                sortOrder: 0,
                limitRate: 0,
                circuitBreakerLimit: 50,
                authPathsStr: '',
                authMode: 'PASS_THROUGH',
                discoveryServiceId: svc.service,
                description: '',
            });
            showRouteModal.value = true;
        }

        // ==================== 用户管理 ====================
        const users = ref([]);
        const showUserModal = ref(false);
        const userForm = reactive({ username: '', password: '' });
        const showPasswordModal = ref(false);
        const passwordForm = reactive({ id: 0, username: '', oldPassword: '', newPassword: '' });

        async function loadUsers() {
            users.value = (await api('/api/auth/users')) || [];
        }

        function openUserModal() {
            Object.assign(userForm, { username: '', password: '' });
            showUserModal.value = true;
        }

        async function createUser() {
            try {
                await api('/api/auth/users', {
                    method: 'POST',
                    body: { username: userForm.username.trim(), password: userForm.password },
                });
                showUserModal.value = false;
                notify('用户已创建');
                await loadUsers();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        async function deleteUser(user) {
            if (user.username === currentUser.value) {
                notify('不能删除当前登录用户', 'error');
                return;
            }
            if (!confirm(`确认删除用户 ${user.username}？`)) return;
            try {
                await api(`/api/auth/users/${user.id}`, { method: 'DELETE' });
                notify(`用户 ${user.username} 已删除`);
                await loadUsers();
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        function openPasswordModal(user) {
            Object.assign(passwordForm, { id: user.id, username: user.username, oldPassword: '', newPassword: '' });
            showPasswordModal.value = true;
        }

        async function changePassword() {
            try {
                await api(`/api/auth/users/${passwordForm.id}/password`, {
                    method: 'PUT',
                    body: { oldPassword: passwordForm.oldPassword, newPassword: passwordForm.newPassword },
                });
                showPasswordModal.value = false;
                notify('密码修改成功');
            } catch { /* 失败提示已在 api 中弹出 */ }
        }

        // ==================== 启动恢复 ====================
        (async () => {
            if (!token.value) return;
            try {
                const me = await api('/api/auth/me');
                currentUser.value = (me && me.username) || currentUser.value;
                go('dashboard');
            } catch {
                // api 内部已强制登出
            }
        })();

        return {
            // 公共
            toast, fmtPct,
            // 登录
            loggedIn, currentUser, loginForm, loginLoading, loginError, doLogin, doLogout,
            // 页面
            page, go,
            // 仪表盘
            overview, metrics, toggleDashboardRefresh, publishRoutes,
            // 路由
            routes, routeTotal, routePageNum, routePageSize, routeSearch, routeEnabledFilter,
            loadRoutes, reloadRoutes, toggleRoute, deleteRoute, openRouteDetail,
            showRouteModal, editingRoute, routeForm, openRouteModal, saveRoute, detailRoute,
            // 实例
            currentRoute, instances, loadInstances, openInstances,
            toggleInstanceHealth, deleteInstance,
            showInstanceModal, editingInstance, instanceForm, openInstanceModal, saveInstance,
            // 服务发现
            discoveryInfo, discoveryServices, loadDiscovery, toggleDiscoveryRefresh, bindService,
            // 用户
            users, showUserModal, userForm, openUserModal, createUser,
            showPasswordModal, passwordForm, openPasswordModal, changePassword, deleteUser,
        };
    },
}).mount('#app');
