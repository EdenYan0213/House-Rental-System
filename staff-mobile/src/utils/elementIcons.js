/**
 * 按需注册 element-plus 图标。
 *
 * 不要用 `Object.entries(ElementPlusIconsVue)` 全量注册（1000+ 个图标），
 * 那会把主包撑大 ~170KB(gzip)，是移动端首屏白屏的主因之一。
 * 这里只注册模板 / 脚本中实际用到的图标，新增图标请补到下方列表。
 */
import {
  ArrowLeft,
  ArrowRight,
  Bell,
  Camera,
  CircleCheck,
  CircleCheckFilled,
  Coin,
  Delete,
  Document,
  Edit,
  House,
  InfoFilled,
  Iphone,
  Location,
  MagicStick,
  Money,
  OfficeBuilding,
  Operation,
  Plus,
  Postcard,
  Promotion,
  Refresh,
  Search,
  Setting,
  Tools,
  User,
  Wallet,
  Warning
} from '@element-plus/icons-vue'

const ICONS = {
  ArrowLeft,
  ArrowRight,
  Bell,
  Camera,
  CircleCheck,
  CircleCheckFilled,
  Coin,
  Delete,
  Document,
  Edit,
  House,
  InfoFilled,
  Iphone,
  Location,
  MagicStick,
  Money,
  OfficeBuilding,
  Operation,
  Plus,
  Postcard,
  Promotion,
  Refresh,
  Search,
  Setting,
  Tools,
  User,
  Wallet,
  Warning
}

export function setupElementIcons(app) {
  for (const [name, component] of Object.entries(ICONS)) {
    app.component(name, component)
  }
}
