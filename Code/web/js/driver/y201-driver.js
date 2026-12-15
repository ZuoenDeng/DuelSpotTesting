/**
 * Y201 数字重量变送器设备层。
 *
 * 与 CL257R / 电阻模块并列：只依赖 ModbusMaster，可共用同一条 485 总线（不同站号）。
 *
 * 用法：
 *   const driver = new Y201Driver({ master, slaveId: 1 });
 *   const weight = await driver.readWeight();     // { raw, kg, step, text }
 *   await driver.readSettings();                  // 量程/最大称量/分度
 */
import { Y201Registers, divisionToStep, formatWeight } from './y201-registers.js';
import { Y201WordOrder, decodeWeight } from './y201-codec.js';

export class Y201Driver {
  #master;
  #slaveId;
  #wordOrder;
  #weightSign;
  #divisionCode = null;
  #settings = null;

  constructor({ master, slaveId = 1, wordOrder = Y201WordOrder.HIGH_FIRST, weightSign = 1 }) {
    this.#master = master;
    this.#slaveId = slaveId;
    this.#wordOrder = wordOrder;
    // 现场传感器下压时读数为负，乘 -1 后显示为正压力
    this.#weightSign = weightSign < 0 ? -1 : 1;
  }

  get master() {
    return this.#master;
  }

  get slaveId() {
    return this.#slaveId;
  }

  set slaveId(value) {
    this.#slaveId = Math.max(1, Math.min(247, Number(value) | 0));
    this.#settings = null;
    this.#divisionCode = null;
  }

  get wordOrder() {
    return this.#wordOrder;
  }

  /** 读一次毛重（1 次请求；分度从缓存或首次读取获得） */
  async readWeight(options = {}) {
    const startedAt = Date.now();
    if (this.#divisionCode === null) await this.readSettings(options);
    const words = await this.#master.readHoldingRegisters(
      this.#slaveId,
      Y201Registers.GROSS_WEIGHT,
      2,
      options,
    );
    const weight = decodeWeight(words, this.#divisionCode, { wordOrder: this.#wordOrder });
    const kg = weight.kg * this.#weightSign;
    return { ...weight, kg, text: formatWeight(kg, weight.step), at: Date.now(), elapsedMs: Date.now() - startedAt };
  }

  /** 读量程 / 最大称量 / 分度（连接后读一次即可） */
  async readSettings(options = {}) {
    const division = await this.#master.readHoldingRegisters(this.#slaveId, Y201Registers.DIVISION, 1, options);
    const rangeWords = await this.#master.readHoldingRegisters(this.#slaveId, Y201Registers.SENSOR_RANGE, 2, options);
    const maxWords = await this.#master.readHoldingRegisters(this.#slaveId, Y201Registers.MAX_CAPACITY, 2, options);
    this.#divisionCode = division[0];
    this.#settings = {
      divisionCode: division[0],
      divisionStep: divisionToStep(division[0]),
      sensorRange: this.decodeInt32(rangeWords),
      maxCapacity: this.decodeInt32(maxWords),
      wordOrder: this.#wordOrder,
      at: Date.now(),
    };
    return this.#settings;
  }

  get settings() {
    return this.#settings;
  }

  /** 连通性探测 */
  async probe(options = {}) {
    const words = await this.#master.readHoldingRegisters(this.#slaveId, Y201Registers.GROSS_WEIGHT, 2, options);
    return { online: true, raw: this.decodeInt32(words) };
  }

  /**
   * 执行手动置零（写 0x005E = 1）。
   * 注意：这会改变变送器零点，属于“动作”，需在界面上二次确认后再调用。
   */
  async executeZero() {
    await this.#master.writeSingleRegister(this.#slaveId, Y201Registers.EXECUTE_ZERO, 1);
  }

  decodeInt32(words) {
    const high = words[0] & 0xffff;
    const low = words[1] & 0xffff;
    const raw = ((high << 16) | low) >>> 0;
    return raw >= 0x80000000 ? raw - 0x100000000 : raw;
  }
}
