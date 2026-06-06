const { createApp, ref, reactive, onMounted, onUnmounted, watch } = Vue;

const BASE = '/api/admin';
const AUTH_BASE = '/api/auth';

createApp({
    setup() {
        // ==================== Auth ====================
        const loggedIn = ref(false);
        const currentUser = ref('');
        const token = ref(localStorage.getItem('token') || '');
        const loginForm = reactive({ username: '', password: '' });
        const loginError = ref('');
        const loginLoading = ref(false);

        async function doLogin() {
            loginError.value = '';
            loginLoading.value = true;
            try {
                const resp = await fetch(AUTH_BASE + '/login', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify(loginForm)
                });
                const data = await resp.json();
                if (data.code === 200) {
                    token.value = data.data.token;
                    currentUser.value = data.data.username;
                    localStorage.setItem('token', token.value);
                    localStorage.setItem('username', currentUser.value);
                    loggedIn.value = true;
                    loginForm.password = '';
                    initDashboard();
                } else {
                    loginError.value = data.message || '登录失败';
                }
            } catch (e) {
                loginError.value = '网络错误';
            } finally {
                loginLoading.value = false;
            }
        }

        function doLogout() {
            token.value = '';
            currentUser.value = '';
            loggedIn.value = false;
            localStorage.removeItem('token');
            localStorage.removeItem('username');
        }

        async function checkAuth() {
            if (!token.value) return;
            try {
                const resp = await fetch(AUTH_BASE + '/me', {
                    headers: { 'Authorization': 'Bearer ' + token.value }
                });
                const data = await resp.json();
                if (data.code === 200) {
                    loggedIn.value = true;
                    currentUser.value = data.data.username;
                    return;
                }
            } catch (e) {}
            doLogout();
        }

        // ==================== State ====================
        const page = ref('dashboard');
        const overview = ref({});
        const metrics = ref({ global: null, routes: [] });
        const routes = ref([]);
        const routeTotal = ref(0);
        const routePageNum = ref(1);
        const routePageSize = ref(10);
        const searchRouteId = ref('');
        const currentRoute = ref(null);
        const detailRoute = ref(null);
        const instances = ref([]);
        const showRouteModal = ref(false);
        const showInstanceModal = ref(false);
        const editingRoute = ref(null);
        const editingInstance = ref(null);
        const autoRefresh = ref(false);
        let refreshTimer = null;

        const routeForm = reactive({
            routeId: '', path: '', enabled: true, sortOrder: 0,
            limitRate: 0, circuitBreakerLimit: 50, authPathsStr: '', description: ''
        });
        const instanceForm = reactive({
            instanceId: '', host: '127.0.0.1', port: 8080,
            weight: 100, healthy: true, scheme: 'http'
        });
        const toast = reactive({ show: false, message: '', type: 'success' });
        let toastTimer = null;

        // ==================== Users ====================
        const users = ref([]);
        const showUserModal = ref(false);
        const showPasswordModal = ref(false);
        const userForm = reactive({ username: '', password: '' });
        const passwordForm = reactive({ id: null, username: '', oldPassword: '', newPassword: '' });

        // ==================== Utils ====================
        function showToast(message, type = 'success') {
            toast.message = message;
            toast.type = type;
            toast.show = true;
            clearTimeout(toastTimer);
            toastTimer = setTimeout(() => { toast.show = false; }, 2500);
        }

        async function request(url, options = {}) {
            try {
                const resp = await fetch(BASE + url, {
                    headers: {
                        'Content-Type': 'application/json',
                        'Authorization': 'Bearer ' + token.value
                    },
                    ...options
                });
                if (resp.status === 401) {
                    doLogout();
                    showToast('登录已过期，请重新登录', 'error');
                    return null;
                }
                const data = await resp.json();
                if (data.code !== 200) {
                    showToast(data.message || '操作失败', 'error');
                    return null;
                }
                return data.data;
            } catch (e) {
                showToast('网络错误: ' + e.message, 'error');
                return null;
            }
        }

        async function authRequest(url, options = {}) {
            try {
                const resp = await fetch(AUTH_BASE + url, {
                    headers: {
                        'Content-Type': 'application/json',
                        'Authorization': 'Bearer ' + token.value
                    },
                    ...options
                });
                if (resp.status === 401) {
                    doLogout();
                    showToast('登录已过期，请重新登录', 'error');
                    return null;
                }
                const data = await resp.json();
                if (data.code !== 200) {
                    showToast(data.message || '操作失败', 'error');
                    return null;
                }
                return data.data;
            } catch (e) {
                showToast('网络错误: ' + e.message, 'error');
                return null;
            }
        }

        function metricsCardClass(type) {
            if (type === 'error') {
                const rate = metrics.value?.global?.errorRate || 0;
                if (rate > 10) return 'stat-card-danger';
                if (rate > 5) return 'stat-card-warning';
            }
            return '';
        }

        // ==================== Dashboard ====================
        async function loadOverview() {
            const data = await request('/dashboard/overview');
            if (data) overview.value = data;
        }

        async function loadMetrics() {
            const data = await request('/metrics');
            if (data) metrics.value = data;
        }

        async function publishRoutes() {
            const data = await request('/routes/publish', { method: 'POST' });
            if (data !== null) {
                showToast('路由已发布到网关');
                loadMetrics();
            }
        }

        function toggleAutoRefresh() {
            autoRefresh.value = !autoRefresh.value;
            if (autoRefresh.value) {
                refreshTimer = setInterval(() => {
                    if (page.value === 'dashboard') {
                        loadOverview();
                        loadMetrics();
                    }
                }, 30000);
            } else {
                clearInterval(refreshTimer);
            }
        }

        // ==================== Routes ====================
        async function loadRoutes() {
            const params = new URLSearchParams({
                pageNum: routePageNum.value,
                pageSize: routePageSize.value
            });
            if (searchRouteId.value) params.append('routeId', searchRouteId.value);
            const data = await request('/routes?' + params);
            if (data) {
                routes.value = data.records;
                routeTotal.value = data.total;
            }
        }

        function openRouteModal(route = null) {
            editingRoute.value = route;
            if (route) {
                routeForm.routeId = route.routeId;
                routeForm.path = route.path;
                routeForm.enabled = route.enabled;
                routeForm.sortOrder = route.sortOrder;
                routeForm.limitRate = route.limitRate;
                routeForm.circuitBreakerLimit = route.circuitBreakerLimit;
                routeForm.authPathsStr = route.authPaths ? route.authPaths.join(', ') : '';
                routeForm.description = route.description || '';
            } else {
                routeForm.routeId = '';
                routeForm.path = '';
                routeForm.enabled = true;
                routeForm.sortOrder = 0;
                routeForm.limitRate = 0;
                routeForm.circuitBreakerLimit = 50;
                routeForm.authPathsStr = '';
                routeForm.description = '';
            }
            showRouteModal.value = true;
        }

        async function saveRoute() {
            const payload = {
                routeId: routeForm.routeId, path: routeForm.path, enabled: routeForm.enabled,
                sortOrder: routeForm.sortOrder, limitRate: routeForm.limitRate,
                circuitBreakerLimit: routeForm.circuitBreakerLimit, description: routeForm.description
            };
            if (routeForm.authPathsStr && routeForm.authPathsStr.trim()) {
                payload.authPaths = routeForm.authPathsStr.split(',').map(s => s.trim()).filter(Boolean);
            } else {
                payload.authPaths = null;
            }

            let result;
            if (editingRoute.value) {
                result = await request('/routes/' + editingRoute.value.id, { method: 'PUT', body: JSON.stringify(payload) });
            } else {
                result = await request('/routes', { method: 'POST', body: JSON.stringify(payload) });
            }
            if (result !== null) {
                showToast(editingRoute.value ? '路由已更新' : '路由已创建');
                showRouteModal.value = false;
                loadRoutes();
                loadOverview();
            }
        }

        async function deleteRoute(route) {
            if (!confirm(`确定删除路由 "${route.routeId}" 及其所有实例？`)) return;
            const data = await request('/routes/' + route.id, { method: 'DELETE' });
            if (data !== null) {
                showToast('路由已删除');
                loadRoutes();
                loadOverview();
            }
        }

        async function toggleRoute(route) {
            const enabled = !route.enabled;
            const data = await request(`/routes/${route.id}/toggle?enabled=${enabled}`, { method: 'PATCH' });
            if (data !== null) {
                showToast(enabled ? '路由已启用' : '路由已禁用');
                route.enabled = enabled;
            }
        }

        async function openRouteDetail(route) {
            const data = await request('/routes/' + route.id);
            if (data) {
                detailRoute.value = data;
                page.value = 'routeDetail';
            }
        }

        // ==================== Instances ====================
        async function openInstances(route) {
            currentRoute.value = route;
            page.value = 'instances';
            await loadInstances();
        }

        async function loadInstances() {
            if (!currentRoute.value) return;
            const data = await request(`/routes/${currentRoute.value.routeId}/instances`);
            if (data) instances.value = data;
        }

        function openInstanceModal(inst = null) {
            editingInstance.value = inst;
            if (inst) {
                instanceForm.instanceId = inst.instanceId;
                instanceForm.host = inst.host;
                instanceForm.port = inst.port;
                instanceForm.weight = inst.weight;
                instanceForm.healthy = inst.healthy;
                instanceForm.scheme = inst.scheme;
            } else {
                instanceForm.instanceId = '';
                instanceForm.host = '127.0.0.1';
                instanceForm.port = 8080;
                instanceForm.weight = 100;
                instanceForm.healthy = true;
                instanceForm.scheme = 'http';
            }
            showInstanceModal.value = true;
        }

        async function saveInstance() {
            const payload = {
                routeId: currentRoute.value.routeId,
                instanceId: instanceForm.instanceId, host: instanceForm.host,
                port: instanceForm.port, weight: instanceForm.weight,
                healthy: instanceForm.healthy, scheme: instanceForm.scheme
            };
            let result;
            if (editingInstance.value) {
                result = await request('/instances/' + editingInstance.value.id, { method: 'PUT', body: JSON.stringify(payload) });
            } else {
                result = await request('/instances', { method: 'POST', body: JSON.stringify(payload) });
            }
            if (result !== null) {
                showToast(editingInstance.value ? '实例已更新' : '实例已创建');
                showInstanceModal.value = false;
                loadInstances();
                loadOverview();
            }
        }

        async function deleteInstance(inst) {
            if (!confirm(`确定删除实例 "${inst.instanceId}"？`)) return;
            const data = await request('/instances/' + inst.id, { method: 'DELETE' });
            if (data !== null) {
                showToast('实例已删除');
                loadInstances();
                loadOverview();
            }
        }

        async function toggleInstanceHealth(inst) {
            const healthy = !inst.healthy;
            const data = await request(`/instances/${inst.id}/health?healthy=${healthy}`, { method: 'PATCH' });
            if (data !== null) {
                showToast(healthy ? '已标记为健康' : '已标记为不健康');
                inst.healthy = healthy;
            }
        }

        // ==================== Lifecycle ====================

        // ==================== User Management ====================
        async function loadUsers() {
            const data = await authRequest('/users');
            if (data) users.value = data;
        }

        function openUserModal() {
            userForm.username = '';
            userForm.password = '';
            showUserModal.value = true;
        }

        async function createUser() {
            if (!userForm.username || !userForm.password) {
                showToast('用户名和密码不能为空', 'error');
                return;
            }
            if (userForm.password.length < 6) {
                showToast('密码不能少于6位', 'error');
                return;
            }
            const data = await authRequest('/users', {
                method: 'POST',
                body: JSON.stringify({ username: userForm.username, password: userForm.password })
            });
            if (data !== null) {
                showToast('用户已创建');
                showUserModal.value = false;
                loadUsers();
            }
        }

        async function deleteUser(user) {
            if (!confirm(`确定删除用户 "${user.username}"？`)) return;
            const data = await authRequest('/users/' + user.id, { method: 'DELETE' });
            if (data !== null) {
                showToast('用户已删除');
                loadUsers();
            }
        }

        function openPasswordModal(user) {
            passwordForm.id = user.id;
            passwordForm.username = user.username;
            passwordForm.oldPassword = '';
            passwordForm.newPassword = '';
            showPasswordModal.value = true;
        }

        async function changePassword() {
            if (!passwordForm.oldPassword || !passwordForm.newPassword) {
                showToast('请填写原密码和新密码', 'error');
                return;
            }
            if (passwordForm.newPassword.length < 6) {
                showToast('新密码不能少于6位', 'error');
                return;
            }
            const data = await authRequest('/users/' + passwordForm.id + '/password', {
                method: 'PUT',
                body: JSON.stringify({ oldPassword: passwordForm.oldPassword, newPassword: passwordForm.newPassword })
            });
            if (data !== null) {
                showToast('密码已修改');
                showPasswordModal.value = false;
            }
        }
        function initDashboard() {
            loadOverview();
            loadMetrics();
            loadRoutes();
        }

        watch(page, (val) => {
            if (val === 'dashboard') {
                loadOverview();
                loadMetrics();
            } else if (val === 'routes') {
                loadRoutes();
            } else if (val === 'users') {
                loadUsers();
            }
        });

        onMounted(() => {
            checkAuth().then(() => {
                if (loggedIn.value) initDashboard();
            });
        });

        onUnmounted(() => {
            if (refreshTimer) clearInterval(refreshTimer);
        });

        return {
            loggedIn, currentUser, loginForm, loginError, loginLoading, doLogin, doLogout,
            page, overview, metrics, metricsCardClass,
            routes, routeTotal, routePageNum, routePageSize, searchRouteId,
            currentRoute, detailRoute, instances, autoRefresh, toggleAutoRefresh,
            showRouteModal, showInstanceModal, editingRoute, editingInstance,
            routeForm, instanceForm, toast,
            users, showUserModal, showPasswordModal, userForm, passwordForm,
            publishRoutes, loadRoutes, openRouteModal, saveRoute, deleteRoute, toggleRoute, openRouteDetail,
            openInstances, loadInstances, openInstanceModal, saveInstance, deleteInstance, toggleInstanceHealth,
            loadUsers, openUserModal, createUser, deleteUser, openPasswordModal, changePassword
        };
    }
}).mount('#app');
